package online.yudream.base.plugin.polls.application;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import online.yudream.base.plugin.polls.domain.Poll;
import online.yudream.base.plugin.polls.domain.PollProposal;
import online.yudream.base.plugin.polls.domain.PollStatus;
import online.yudream.base.plugin.polls.domain.PollType;
import online.yudream.base.plugin.polls.domain.ProposalStatus;
import online.yudream.base.plugin.polls.infrastructure.Ids;
import online.yudream.base.plugin.polls.infrastructure.ProposalRepository;
import online.yudream.base.plugin.polls.risk.RiskGuard;

/**
 * 玩家提案用例：提交、撤回、审核通过（生成正式投票）与驳回。
 *
 * <p>通过审核时先创建投票、再把提案标记为 APPROVED；两步之间若失败，提案保持 PENDING，
 * 管理员可以重试，不会出现「提案已通过但没有对应投票」的半成品状态。</p>
 */
public final class ProposalService {
    private static final int MAX_PROPOSAL_OPTIONS = 12;

    private final ProposalRepository proposals;
    private final PollService polls;
    private final SettingsService settings;
    private final EligibilityService eligibility;
    private final RiskGuard risk;

    public ProposalService(ProposalRepository proposals, PollService polls, SettingsService settings,
                           EligibilityService eligibility, RiskGuard risk) {
        this.proposals = proposals;
        this.polls = polls;
        this.settings = settings;
        this.eligibility = eligibility;
        this.risk = risk;
    }

    public PollProposal submit(String userId, String userLabel, String ip, ProposalPayload payload) {
        if (!settings.enabled()) {
            throw new IllegalStateException("投票功能当前未启用");
        }
        if (!settings.proposalsEnabled()) {
            throw new IllegalStateException("当前未开放玩家发起投票");
        }
        if (payload == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        String title = payload.title() == null ? "" : payload.title().trim();
        String description = payload.description() == null ? "" : payload.description().trim();
        if (title.isEmpty() || title.length() > settings.proposalMaxTitleLength()) {
            throw new IllegalArgumentException("标题需为 1-" + settings.proposalMaxTitleLength() + " 个字符");
        }
        if (description.isEmpty() || description.length() > settings.proposalMaxDescriptionLength()) {
            throw new IllegalArgumentException("请填写投票说明，最多 " + settings.proposalMaxDescriptionLength() + " 字");
        }
        List<String> options = new ArrayList<>();
        if (payload.options() != null) {
            for (String raw : payload.options()) {
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                options.add(raw.trim());
                if (options.size() >= MAX_PROPOSAL_OPTIONS) {
                    break;
                }
            }
        }
        if (options.size() < settings.minOptions()) {
            throw new IllegalArgumentException("至少需要 " + settings.minOptions() + " 个有效选项");
        }

        EligibilityService.Decision decision = eligibility.evaluateProposal(userId, settings);
        if (!decision.eligible()) {
            throw new IllegalStateException(decision.reason());
        }

        var riskDecision = risk.check(risk.proposeAction(), userId, ip);
        if (!riskDecision.allowed()) {
            throw new RiskRejectedException(riskDecision);
        }
        boolean saved = false;
        try {
            long now = System.currentTimeMillis();
            PollProposal proposal = new PollProposal(Ids.newId(), title, description,
                    PollType.fromDoc(payload.type()), options, userId, userLabel,
                    ProposalStatus.PENDING, "", "", 0, now, now);
            proposals.save(proposal);
            saved = true;
            return proposal;
        }
        finally {
            if (!saved) {
                risk.rollback(risk.proposeAction(), userId);
            }
        }
    }

    public List<PollProposal> listMine(String userId) {
        return proposals.listAll().stream()
                .filter(proposal -> userId.equals(proposal.proposerId()))
                .toList();
    }

    public PageResult<PollProposal> queryAdmin(String status, String keyword, int page, int size) {
        String statusFilter = status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
        String needle = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        List<PollProposal> filtered = proposals.listAll().stream()
                .filter(proposal -> statusFilter.isEmpty() || "all".equals(statusFilter)
                        || proposal.status().code().equals(statusFilter))
                .filter(proposal -> needle.isEmpty()
                        || proposal.title().toLowerCase(Locale.ROOT).contains(needle)
                        || proposal.proposerLabel().toLowerCase(Locale.ROOT).contains(needle))
                .toList();
        int from = Math.min((page - 1) * size, filtered.size());
        int to = Math.min(from + size, filtered.size());
        return PageResult.of(filtered.subList(from, to), filtered.size());
    }

    public PollProposal require(String id) {
        if (id == null || id.isBlank()) {
            throw new NotFoundException("投票申请不存在");
        }
        return proposals.findById(id).orElseThrow(() -> new NotFoundException("投票申请不存在"));
    }

    public PollProposal withdraw(String id, String userId) {
        PollProposal proposal = require(id);
        if (!proposal.status().equals(ProposalStatus.PENDING)) {
            throw new IllegalStateException("只有待审核的申请可以撤回");
        }
        if (!userId.equals(proposal.proposerId())) {
            throw new IllegalStateException("只能撤回自己的申请");
        }
        PollProposal rejected = withStatus(proposal, ProposalStatus.REJECTED, "申请人已撤回", userId);
        proposals.save(rejected);
        return rejected;
    }

    public PollProposal reject(String id, String reviewerId, String reason) {
        PollProposal proposal = require(id);
        if (!proposal.status().equals(ProposalStatus.PENDING)) {
            throw new IllegalStateException("该申请已处理过");
        }
        PollProposal rejected = withStatus(proposal, ProposalStatus.REJECTED,
                reason == null || reason.isBlank() ? "未通过审核" : reason.trim(), reviewerId);
        proposals.save(rejected);
        return rejected;
    }

    /** 审核通过：按管理员给的时长创建正式投票，并把提案置为 APPROVED。 */
    public Map<String, Object> approve(String id, String reviewerId, Integer durationDays) {
        PollProposal proposal = require(id);
        if (!proposal.status().equals(ProposalStatus.PENDING)) {
            throw new IllegalStateException("该申请已处理过");
        }
        if (proposal.options().size() < settings.minOptions()) {
            throw new IllegalStateException("申请选项不足，无法通过");
        }
        int days = durationDays == null ? settings.proposalApproveDays()
                : Math.max(1, Math.min(90, durationDays));
        long now = System.currentTimeMillis();
        PollPayload payload = new PollPayload(proposal.title(), proposal.description(),
                proposal.type().code(), PollStatus.ACTIVE.code(), proposal.options(), null,
                now, now + days * 24L * 60 * 60 * 1000, false, true, false, 0, 0,
                Poll.SOURCE_PLAYER, "玩家投票", "", proposal.id());
        Poll poll = polls.create(payload);
        PollProposal approved = withStatus(proposal, ProposalStatus.APPROVED, "", reviewerId);
        proposals.save(approved);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("pollId", poll.id());
        result.put("proposal", approved);
        return result;
    }

    public long countActiveByUser(String userId) {
        return polls.listPublic().stream()
                .filter(poll -> poll.source().equals(Poll.SOURCE_PLAYER))
                .filter(poll -> poll.status() == PollStatus.ACTIVE)
                .filter(poll -> {
                    if (poll.proposalId().isBlank()) {
                        return false;
                    }
                    return proposals.findById(poll.proposalId())
                            .map(proposal -> userId.equals(proposal.proposerId()))
                            .orElse(false);
                })
                .count();
    }

    private static PollProposal withStatus(PollProposal proposal, ProposalStatus status, String reason,
                                           String reviewerId) {
        return new PollProposal(proposal.id(), proposal.title(), proposal.description(), proposal.type(),
                proposal.options(), proposal.proposerId(), proposal.proposerLabel(), status, reason,
                reviewerId == null ? "" : reviewerId, System.currentTimeMillis(), proposal.createdAt(),
                System.currentTimeMillis());
    }
}
