package online.yudream.base.plugin.polls.application;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import online.yudream.base.plugin.polls.domain.Ballot;
import online.yudream.base.plugin.polls.domain.Poll;
import online.yudream.base.plugin.polls.domain.PollOption;
import online.yudream.base.plugin.polls.domain.PollStatus;
import online.yudream.base.plugin.polls.domain.PollType;
import online.yudream.base.plugin.polls.infrastructure.BallotRepository;
import online.yudream.base.plugin.polls.infrastructure.Ids;
import online.yudream.base.plugin.polls.infrastructure.PollRepository;
import online.yudream.base.plugin.polls.risk.RiskDecision;
import online.yudream.base.plugin.polls.risk.RiskGuard;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * 投票用例：创建/编辑/关闭、公开查询、资格判定与提交。
 *
 * <p>并发策略：文档存储没有事务，因此「一人一票」靠三件事保证——
 * 同一投票的内存串行锁（单实例内），票根文档整批替换（一人一份、不会重复插入），
 * 主记录的 version 乐观锁（计数缓存必须基于最新版本落库）。多实例部署时票根仍不会重复，
 * 计数缓存可能短暂落后，读取时以票根重算的值为准。</p>
 */
public final class PollService implements online.yudream.base.plugin.polls.api.PollsApi {
    private final PollRepository polls;
    private final BallotRepository ballots;
    private final SettingsService settings;
    private final RiskGuard risk;
    private final EligibilityService eligibility;
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();

    public PollService(PollRepository polls, BallotRepository ballots, SettingsService settings,
                       RiskGuard risk, EligibilityService eligibility) {
        this.polls = polls;
        this.ballots = ballots;
        this.settings = settings;
        this.risk = risk;
        this.eligibility = eligibility;
    }

    // === 公开面 ===

    /** 公开列表：草稿不出现在公开列表；按进行中 → 已结束，各自创建时间倒序。 */
    public List<Poll> listPublic() {
        requireEnabled();
        long now = System.currentTimeMillis();
        List<Poll> visible = polls.listAll().stream()
                .filter(poll -> poll.status() != PollStatus.DRAFT)
                .sorted(Comparator
                        .comparingInt((Poll poll) -> poll.acceptingVotes(now) ? 0 : 1)
                        .thenComparing(Comparator.comparingLong(Poll::createdAt).reversed()))
                .toList();
        return visible;
    }

    public Poll require(String id) {
        requireEnabled();
        if (id == null || id.isBlank()) {
            throw new NotFoundException("投票不存在或已删除");
        }
        return polls.findById(id).orElseThrow(() -> new NotFoundException("投票不存在或已删除"));
    }

    public Poll requirePublic(String id) {
        Poll poll = require(id);
        if (poll.status() == PollStatus.DRAFT) {
            throw new NotFoundException("投票不存在或尚未发布");
        }
        return poll;
    }

    /** 是否对当前用户公开计数：已结束、或投票允许提前公开。 */
    public boolean revealCounts(Poll poll, long now) {
        if (!poll.acceptingVotes(now)) {
            return true;
        }
        return poll.showResultsBeforeEnd();
    }

    public List<String> myOptionIds(String pollId, String voterKey) {
        if (voterKey == null || voterKey.isBlank()) {
            return List.of();
        }
        return ballots.findByVoter(pollId, voterKey).map(Ballot::optionIds).orElse(List.of());
    }

    public Map<String, Object> eligibility(String pollId, String userId, String ip) {
        Poll poll = requirePublic(pollId);
        long now = System.currentTimeMillis();
        boolean hasVoted = userId != null && !userId.isBlank() && ballots.findByVoter(pollId, userId).isPresent();
        RiskDecision pre = risk.precheck(ip);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("hasVoted", hasVoted);
        if (!pre.allowed()) {
            result.put("eligible", false);
            result.put("reason", pre.message());
            return result;
        }
        if (!poll.acceptingVotes(now)) {
            result.put("eligible", false);
            result.put("reason", poll.expired(now) || poll.status() == PollStatus.CLOSED ? "投票已结束" : "投票尚未开始");
            return result;
        }
        if (hasVoted && !poll.allowRevote()) {
            result.put("eligible", false);
            result.put("reason", "您已投过票");
            return result;
        }
        if (poll.minServerDays() > 0 || poll.maxInactiveDays() > 0) {
            EligibilityService.Decision decision = eligibility.evaluate(poll, userId);
            if (!decision.eligible()) {
                result.put("eligible", false);
                result.put("reason", decision.reason());
                return result;
            }
        }
        result.put("eligible", true);
        result.put("reason", "");
        return result;
    }

    // === 游戏内提醒 ===

    @Override
    public List<OpenPoll> open() {
        if (!settings.enabled()) return List.of();
        long now = System.currentTimeMillis();
        return polls.listAll().stream().filter(poll -> poll.acceptingVotes(now))
                .sorted(Comparator.comparingLong(Poll::createdAt).reversed())
                .map(poll -> new OpenPoll(poll.id(), poll.title(), poll.startAt(), poll.endAt())).toList();
    }

    @Override
    public List<OpenPoll> pending(String userId) {
        if (userId == null || userId.isBlank()) return List.of();
        return open().stream().filter(poll -> ballots.findByVoter(poll.id(), userId).isEmpty()
                && eligibilityDecision(poll.id(), userId).eligible()).toList();
    }

    // === 提交投票 ===

    public void vote(String pollId, String userId, String voterLabel, String ip, List<String> rawOptionIds,
                     List<String> ipBlacklist) {
        requireEnabled();
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("请先登录后再参与投票");
        }
        List<String> optionIds = normalizeOptionIds(rawOptionIds);
        if (optionIds.isEmpty()) {
            throw new IllegalArgumentException("请选择投票选项");
        }
        Object lock = locks.computeIfAbsent(pollId, key -> new Object());
        synchronized (lock) {
            Poll poll = requirePublic(pollId);
            long now = System.currentTimeMillis();
            if (!poll.acceptingVotes(now)) {
                throw new IllegalStateException(poll.expired(now) ? "投票已结束" : "投票尚未开始");
            }
            if (poll.type() == PollType.SINGLE && optionIds.size() > 1) {
                throw new IllegalArgumentException("单选投票只能选择一个选项");
            }
            if (optionIds.size() > settings.maxOptions()) {
                throw new IllegalArgumentException("最多选择 " + settings.maxOptions() + " 个选项");
            }
            List<String> validIds = poll.optionIds();
            for (String optionId : optionIds) {
                if (!validIds.contains(optionId)) {
                    throw new IllegalArgumentException("选项无效");
                }
            }
            List<Ballot> existing = ballots.listByPoll(pollId);
            Optional<Ballot> mine = existing.stream()
                    .filter(ballot -> userId.equals(ballot.voterKey()))
                    .findFirst();
            if (mine.isPresent() && !poll.allowRevote()) {
                throw new IllegalStateException("您已投过票");
            }
            if (settings.riskPinVoter() && mine.isPresent() && !mine.get().ipHash().isEmpty()
                    && !mine.get().ipHash().equals(IpFingerprint.hash(ip))) {
                throw new IllegalStateException("检测到网络环境变化，为避免刷票请使用与首次投票相同的网络");
            }
            if (poll.minServerDays() > 0 || poll.maxInactiveDays() > 0) {
                EligibilityService.Decision decision = eligibility.evaluate(poll, userId);
                if (!decision.eligible()) {
                    throw new IllegalStateException(decision.reason());
                }
            }

            RiskDecision decision = risk.check(risk.voteAction(), userId, ip);
            if (!decision.allowed()) {
                throw new RiskRejectedException(decision);
            }
            boolean applied = false;
            try {
                List<Ballot> next = new ArrayList<>(existing.stream()
                        .filter(ballot -> !userId.equals(ballot.voterKey()))
                        .toList());
                next.add(new Ballot(pollId, userId, optionIds, voterLabel, IpFingerprint.hash(ip),
                        mine.map(Ballot::createdAt).orElse(now), now));
                ballots.replaceAll(pollId, next);
                applied = true;
            }
            finally {
                if (!applied) {
                    risk.rollback(risk.voteAction(), userId);
                }
            }
            recalculate(poll, ballots.listByPoll(pollId));
        }
    }

    // === 管理面 ===

    public PageResult<Poll> queryAdmin(String keyword, String status, int page, int size) {
        String needle = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        String statusFilter = status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
        List<Poll> filtered = polls.listAll().stream()
                .filter(poll -> needle.isEmpty()
                        || poll.title().toLowerCase(Locale.ROOT).contains(needle)
                        || poll.description().toLowerCase(Locale.ROOT).contains(needle))
                .filter(poll -> statusFilter.isEmpty() || poll.status().code().equals(statusFilter))
                .toList();
        int from = Math.min((page - 1) * size, filtered.size());
        int to = Math.min(from + size, filtered.size());
        return PageResult.of(filtered.subList(from, to), filtered.size());
    }

    public Poll create(PollPayload payload) {
        long now = System.currentTimeMillis();
        NormalizedPoll normalized = normalize(payload, now, null);
        Poll poll = new Poll(Ids.newId(), normalized.title(), normalized.description(), normalized.type(),
                normalized.status(), normalized.startAt(), normalized.endAt(), normalized.allowRevote(),
                normalized.showResultsBeforeEnd(), normalized.showVoterNames(), normalized.minServerDays(),
                normalized.maxInactiveDays(), normalized.source(), normalized.sourceLabel(),
                normalized.tagColor(), normalized.proposalId(), normalized.options(),
                0, 0, now, now, 0);
        polls.save(poll);
        return poll;
    }

    public Poll update(String id, PollPayload payload) {
        Poll existing = require(id);
        long now = System.currentTimeMillis();
        NormalizedPoll normalized = normalize(payload, now, existing);
        Poll updated = new Poll(existing.id(), normalized.title(), normalized.description(),
                normalized.type(), normalized.status(), normalized.startAt(), normalized.endAt(),
                normalized.allowRevote(), normalized.showResultsBeforeEnd(), normalized.showVoterNames(),
                normalized.minServerDays(), normalized.maxInactiveDays(), normalized.source(),
                normalized.sourceLabel(), normalized.tagColor(), normalized.proposalId(),
                normalized.options(), existing.totalVotes(), existing.participantCount(),
                existing.createdAt(), now, existing.version() + 1);
        polls.save(updated);
        return updated;
    }

    /** 关闭投票：只改状态，票根保留；关闭后可随时翻看结果。 */
    public Poll close(String id) {
        Poll existing = require(id);
        Poll closed = new Poll(existing.id(), existing.title(), existing.description(), existing.type(),
                PollStatus.CLOSED, existing.startAt(), existing.endAt(), existing.allowRevote(),
                existing.showResultsBeforeEnd(), existing.showVoterNames(), existing.minServerDays(),
                existing.maxInactiveDays(), existing.source(), existing.sourceLabel(), existing.tagColor(),
                existing.proposalId(), existing.options(), existing.totalVotes(),
                existing.participantCount(), existing.createdAt(), System.currentTimeMillis(),
                existing.version() + 1);
        polls.save(closed);
        return closed;
    }

    public Poll reopen(String id) {
        Poll existing = require(id);
        Poll reopened = new Poll(existing.id(), existing.title(), existing.description(), existing.type(),
                PollStatus.ACTIVE, existing.startAt(), existing.endAt(), existing.allowRevote(),
                existing.showResultsBeforeEnd(), existing.showVoterNames(), existing.minServerDays(),
                existing.maxInactiveDays(), existing.source(), existing.sourceLabel(), existing.tagColor(),
                existing.proposalId(), existing.options(), existing.totalVotes(),
                existing.participantCount(), existing.createdAt(), System.currentTimeMillis(),
                existing.version() + 1);
        polls.save(reopened);
        return reopened;
    }

    /** 删除投票：主记录与票根一起删除；票根删不掉时主记录也不删，避免孤儿数据。 */
    public void delete(String id) {
        Poll existing = require(id);
        ballots.deleteByPoll(existing.id());
        polls.delete(existing.id());
        locks.remove(id);
    }

    public List<Ballot> listBallots(String pollId) {
        require(pollId);
        return ballots.listByPoll(pollId);
    }

    /** 参与资格的详细判定（供资质接口回传判定来源）。 */
    public EligibilityService.Decision eligibilityDecision(String pollId, String userId) {
        Poll poll = requirePublic(pollId);
        if (poll.minServerDays() <= 0 && poll.maxInactiveDays() <= 0) {
            return EligibilityService.Decision.ok("not-required");
        }
        return eligibility.evaluate(poll, userId);
    }

    public List<PollOption> currentOptions(Poll poll) {
        return recountOptions(poll.options(), ballots.listByPoll(poll.id()));
    }

    // === 内部 ===

    private void recalculate(Poll poll, List<Ballot> ballotsOfPoll) {
        List<PollOption> options = recountOptions(poll.options(), ballotsOfPoll);
        long totalVotes = options.stream().mapToLong(PollOption::voteCount).sum();
        long participants = ballotsOfPoll.size();
        Poll counted = poll.withCounters(options, totalVotes, participants, System.currentTimeMillis());
        boolean updated = false;
        try {
            updated = polls.saveIfVersionAtMost(counted, poll.version());
        }
        catch (UnsupportedOperationException | LinkageError ignored) {
            // 旧宿主没有条件更新：退回普通保存（单实例内由投票锁兜底）
        }
        if (!updated) {
            polls.save(counted);
        }
    }

    private static List<PollOption> recountOptions(List<PollOption> options, List<Ballot> ballots) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (PollOption option : options) {
            counts.put(option.id(), 0L);
        }
        for (Ballot ballot : ballots) {
            for (String optionId : ballot.optionIds()) {
                counts.computeIfPresent(optionId, (key, value) -> value + 1);
            }
        }
        List<PollOption> recounted = new ArrayList<>();
        for (PollOption option : options) {
            recounted.add(new PollOption(option.id(), option.text(), option.order(),
                    counts.getOrDefault(option.id(), 0L)));
        }
        return recounted;
    }

    private NormalizedPoll normalize(PollPayload payload, long now, Poll existing) {
        if (payload == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        String title = payload.title() == null ? "" : payload.title().trim();
        if (title.isEmpty()) {
            throw new IllegalArgumentException("请填写投票标题");
        }
        if (title.length() > 120) {
            throw new IllegalArgumentException("标题最多 120 个字符");
        }
        String description = payload.description() == null ? "" : payload.description().trim();
        if (description.length() > 5000) {
            throw new IllegalArgumentException("投票说明最多 5000 个字符");
        }
        PollType type = payload.type() == null ? PollType.SINGLE : PollType.fromDoc(payload.type());
        PollStatus status = payload.status() == null
                ? (existing == null ? PollStatus.ACTIVE : existing.status())
                : PollStatus.fromDoc(payload.status());

        List<String> texts = new ArrayList<>();
        if (payload.options() != null) {
            for (String raw : payload.options()) {
                if (raw == null) {
                    continue;
                }
                String text = raw.trim();
                if (text.isEmpty()) {
                    continue;
                }
                if (text.length() > settings.maxOptionTextLength()) {
                    throw new IllegalArgumentException("选项文字最多 " + settings.maxOptionTextLength() + " 个字符");
                }
                texts.add(text);
            }
        }

        List<PollOption> options;
        boolean hasVotes = existing != null && (existing.totalVotes() > 0 || existing.participantCount() > 0);
        if (hasVotes) {
            // 已有投票：只允许按 id 改文字，不能增删选项，避免票根指向不存在的选项
            if (payload.options() != null && payload.optionIds() != null) {
                options = new ArrayList<>();
                for (PollOption option : existing.options()) {
                    int index = payload.optionIds().indexOf(option.id());
                    String text = index >= 0 && index < texts.size() ? texts.get(index) : option.text();
                    options.add(new PollOption(option.id(), text, option.order(), option.voteCount()));
                }
            }
            else {
                options = existing.options();
            }
        }
        else {
            if (texts.size() < settings.minOptions()) {
                throw new IllegalArgumentException("至少需要 " + settings.minOptions() + " 个投票选项");
            }
            if (texts.size() > settings.maxOptions()) {
                throw new IllegalArgumentException("最多 " + settings.maxOptions() + " 个投票选项");
            }
            options = new ArrayList<>();
            for (int i = 0; i < texts.size(); i++) {
                options.add(new PollOption(Ids.newId(), texts.get(i), i, 0));
            }
        }

        long startAt = payload.startAt() != null ? payload.startAt()
                : existing != null ? existing.startAt() : 0L;
        long endAt = payload.endAt() != null ? payload.endAt()
                : existing != null ? existing.endAt() : defaultEndAt(now);
        if (startAt < 0 || endAt < 0) {
            throw new IllegalArgumentException("时间不能为负数");
        }
        if (endAt > 0 && startAt > 0 && endAt <= startAt) {
            throw new IllegalArgumentException("结束时间必须晚于开始时间");
        }

        int minServerDays = payload.minServerDays() != null ? Math.max(0, payload.minServerDays())
                : existing != null ? existing.minServerDays() : 0;
        int maxInactiveDays = payload.maxInactiveDays() != null ? Math.max(0, payload.maxInactiveDays())
                : existing != null ? existing.maxInactiveDays() : 0;
        boolean allowRevote = payload.allowRevote() != null ? payload.allowRevote()
                : existing != null ? existing.allowRevote() : settings.allowRevoteDefault();
        boolean showResultsBeforeEnd = payload.showResultsBeforeEnd() != null ? payload.showResultsBeforeEnd()
                : existing != null ? existing.showResultsBeforeEnd() : settings.resultsBeforeEndDefault();
        boolean showVoterNames = payload.showVoterNames() != null ? payload.showVoterNames()
                : existing != null ? existing.showVoterNames() : settings.showVoterNamesDefault();

        return new NormalizedPoll(title, description, type, status, startAt, endAt, allowRevote,
                showResultsBeforeEnd, showVoterNames, minServerDays, maxInactiveDays,
                payload.source() == null || payload.source().isBlank()
                        ? (existing != null ? existing.source() : Poll.SOURCE_OFFICIAL)
                        : payload.source().trim(),
                payload.sourceLabel() == null ? (existing != null ? existing.sourceLabel() : "") : payload.sourceLabel().trim(),
                payload.tagColor() == null ? (existing != null ? existing.tagColor() : "") : payload.tagColor().trim(),
                payload.proposalId() == null ? (existing != null ? existing.proposalId() : "") : payload.proposalId().trim(),
                options);
    }

    private long defaultEndAt(long now) {
        return now + settings.defaultDurationDays() * 24L * 60 * 60 * 1000;
    }

    private void requireEnabled() {
        if (!settings.enabled()) {
            throw new IllegalStateException("投票功能当前未启用");
        }
    }

    private static List<String> normalizeOptionIds(List<String> raw) {
        List<String> ids = new ArrayList<>();
        if (raw == null) {
            return ids;
        }
        for (String item : raw) {
            if (item != null && !item.isBlank() && !ids.contains(item.trim())) {
                ids.add(item.trim());
            }
        }
        return ids;
    }

    private record NormalizedPoll(String title, String description, PollType type, PollStatus status,
                                  long startAt, long endAt, boolean allowRevote,
                                  boolean showResultsBeforeEnd, boolean showVoterNames,
                                  int minServerDays, int maxInactiveDays, String source,
                                  String sourceLabel, String tagColor, String proposalId,
                                  List<PollOption> options) {
    }
}
