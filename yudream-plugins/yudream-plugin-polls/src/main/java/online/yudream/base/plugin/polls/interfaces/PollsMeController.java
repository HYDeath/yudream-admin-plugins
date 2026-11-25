package online.yudream.base.plugin.polls.interfaces;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.polls.application.EligibilityService;
import online.yudream.base.plugin.polls.application.PollService;
import online.yudream.base.plugin.polls.application.ProposalPayload;
import online.yudream.base.plugin.polls.application.ProposalService;
import online.yudream.base.plugin.polls.application.SettingsService;
import online.yudream.base.plugin.polls.application.RiskRejectedException;
import online.yudream.base.plugin.polls.application.UserLabels;
import online.yudream.base.plugin.polls.bootstrap.PollsPlugin;
import online.yudream.base.plugin.polls.domain.Ballot;
import online.yudream.base.plugin.polls.domain.Poll;
import online.yudream.base.plugin.polls.domain.PollOption;
import online.yudream.base.plugin.polls.infrastructure.JsonSupport;
import online.yudream.base.plugin.polls.interfaces.support.HttpSupport;
import online.yudream.base.plugin.polls.interfaces.support.Views;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;

/**
 * 玩家端接口（/me/**）：以宿主登录用户为主体，不再接收 openid。
 *
 * <p>投票人身份取 {@code principal.userId()}；未登录一律 401。
 * 展示文案里的 voterLabel 取用户昵称，不回传 QQ 号或 IP。</p>
 */
public final class PollsMeController {
    private final PollService polls;
    private final ProposalService proposals;
    private final SettingsService settings;
    private final UserLabels userLabels;
    private final JsonSupport json;

    public PollsMeController(PollService polls, ProposalService proposals, SettingsService settings,
                             UserLabels userLabels, JsonSupport json) {
        this.polls = polls;
        this.proposals = proposals;
        this.settings = settings;
        this.userLabels = userLabels;
        this.json = json;
    }

    /** 玩家端页面初始化：功能开关与提案参数，前端据此渲染或隐藏入口。 */
    @PluginHttpEndpoint(method = "GET", path = "/me/meta", permission = PollsPlugin.USE_PERMISSION)
    public PluginHttpResponse meta(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("enabled", settings.enabled());
            data.put("proposalsEnabled", settings.enabled() && settings.proposalsEnabled());
            data.put("minOptions", settings.minOptions());
            data.put("maxOptions", settings.maxOptions());
            data.put("maxOptionTextLength", settings.maxOptionTextLength());
            data.put("proposalMaxOptions", 12);
            data.put("proposalMaxTitleLength", settings.proposalMaxTitleLength());
            data.put("proposalMaxDescriptionLength", settings.proposalMaxDescriptionLength());
            data.put("proposalMinRegisterDays", settings.proposalMinRegisterDays());
            data.put("proposalRequireTodayLogin", settings.proposalRequireTodayLogin());
            data.put("proposalMaxPending", settings.proposalMaxPending());
            data.put("riskEnabled", settings.riskEnabled());
            return PluginHttpResponse.ok(data);
        });
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/polls", permission = PollsPlugin.USE_PERMISSION)
    public PluginHttpResponse list(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            long now = System.currentTimeMillis();
            List<Map<String, Object>> records = polls.listPublic().stream()
                    .map(poll -> Views.summaryView(poll, poll.acceptingVotes(now)))
                    .toList();
            return PluginHttpResponse.ok(Map.of("records", records));
        });
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/polls/{id}", permission = PollsPlugin.USE_PERMISSION)
    public PluginHttpResponse detail(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            Poll poll = polls.requirePublic(HttpSupport.segmentAfter(request.path(), "polls"));
            long now = System.currentTimeMillis();
            boolean reveal = polls.revealCounts(poll, now);
            String userId = userId(request.principal());
            return PluginHttpResponse.ok(Views.detailView(poll, poll.acceptingVotes(now), reveal,
                    polls.myOptionIds(poll.id(), userId)));
        });
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/polls/{id}/results", permission = PollsPlugin.USE_PERMISSION)
    public PluginHttpResponse results(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            Poll poll = polls.requirePublic(HttpSupport.segmentAfter(request.path(), "polls"));
            long now = System.currentTimeMillis();
            if (!polls.revealCounts(poll, now)) {
                return PluginHttpResponse.rawJson(403,
                        Map.of("code", 403, "message", "投票未结束，暂不公开结果"));
            }
            return PluginHttpResponse.ok(Views.resultsView(poll, polls.currentOptions(poll)));
        });
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/polls/{id}/eligibility", permission = PollsPlugin.USE_PERMISSION)
    public PluginHttpResponse eligibility(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            String pollId = HttpSupport.segmentAfter(request.path(), "polls");
            Map<String, Object> result = new LinkedHashMap<>(
                    polls.eligibility(pollId, userId(request.principal()), HttpSupport.clientIp(request)));
            EligibilityService.Decision decision = polls.eligibilityDecision(pollId, userId(request.principal()));
            result.put("activitySource", decision.activitySource());
            return PluginHttpResponse.ok(result);
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/polls/{id}/vote", permission = PollsPlugin.USE_PERMISSION)
    public PluginHttpResponse vote(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            String pollId = HttpSupport.segmentAfter(request.path(), "polls");
            String userId = userId(request.principal());
            var body = json.readTree(request.body());
            List<String> optionIds = json.readStringList(body.path("optionIds"));
            if (optionIds.isEmpty()) {
                optionIds = json.readStringList(body.path("option_ids"));
            }
            try {
                polls.vote(pollId, userId, voterLabel(request.principal()), HttpSupport.clientIp(request),
                        optionIds, settings.riskIpBlacklist());
            }
            catch (RiskRejectedException e) {
                return riskDenied(e);
            }
            return PluginHttpResponse.ok(Map.of("success", true, "message", "投票成功"));
        });
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/proposals", permission = PollsPlugin.USE_PERMISSION)
    public PluginHttpResponse myProposals(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            String userId = userId(request.principal());
            List<Map<String, Object>> records = proposals.listMine(userId).stream()
                    .map(proposal -> Views.proposalView(proposal, userLabels.label(proposal.proposerId())))
                    .toList();
            return PluginHttpResponse.ok(Map.of("records", records,
                    "proposalsEnabled", settings.enabled() && settings.proposalsEnabled()));
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/proposals", permission = PollsPlugin.USE_PERMISSION)
    public PluginHttpResponse submitProposal(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            ProposalPayload payload = json.read(request.body(), ProposalPayload.class);
            try {
                var proposal = proposals.submit(userId(request.principal()), voterLabel(request.principal()),
                        HttpSupport.clientIp(request), payload);
                return PluginHttpResponse.ok(Map.of("success", true,
                        "message", "投票申请已提交，等待管理员审核",
                        "proposal", Views.proposalView(proposal, userLabels.label(proposal.proposerId()))));
            }
            catch (RiskRejectedException e) {
                return riskDenied(e);
            }
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/proposals/{id}/withdraw", permission = PollsPlugin.USE_PERMISSION)
    public PluginHttpResponse withdraw(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            String id = HttpSupport.segmentAfter(request.path(), "proposals");
            var proposal = proposals.withdraw(id, userId(request.principal()));
            return PluginHttpResponse.ok(Map.of("success", true,
                    "proposal", Views.proposalView(proposal, userLabels.label(proposal.proposerId()))));
        });
    }

    // === 内部 ===

    private static String userId(PluginPrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw new IllegalStateException("请先登录后再操作");
        }
        return String.valueOf(principal.userId());
    }

    private String voterLabel(PluginPrincipal principal) {
        if (principal == null || principal.userId() == null) {
            return "";
        }
        return userLabels.label(String.valueOf(principal.userId()));
    }

    private static PluginHttpResponse riskDenied(RiskRejectedException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", 429);
        body.put("message", e.getMessage());
        body.put("reason", e.reason());
        if (e.retryAfterSeconds() > 0) {
            body.put("retryAfterSeconds", e.retryAfterSeconds());
        }
        return PluginHttpResponse.rawJson(429, body);
    }
}
