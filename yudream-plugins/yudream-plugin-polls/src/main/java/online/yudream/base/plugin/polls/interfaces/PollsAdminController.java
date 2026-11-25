package online.yudream.base.plugin.polls.interfaces;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.polls.application.PollPayload;
import online.yudream.base.plugin.polls.application.PollService;
import online.yudream.base.plugin.polls.application.ProposalService;
import online.yudream.base.plugin.polls.application.SettingsService;
import online.yudream.base.plugin.polls.application.UserLabels;
import online.yudream.base.plugin.polls.bootstrap.PollsPlugin;
import online.yudream.base.plugin.polls.domain.Ballot;
import online.yudream.base.plugin.polls.domain.Poll;
import online.yudream.base.plugin.polls.infrastructure.JsonSupport;
import online.yudream.base.plugin.polls.interfaces.support.HttpSupport;
import online.yudream.base.plugin.polls.interfaces.support.Views;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

/**
 * 管理端接口（/admin/**）：投票与提案的维护，全部端点要求 MANAGE 权限。
 *
 * <p>投票人明细单独走 /admin/polls/{id}/ballots，且只在投票开启 showVoterNames
 * 或管理员明确请求时返回展示名；IP 永远只回指纹，不回明文。</p>
 */
public final class PollsAdminController {
    private final PollService polls;
    private final ProposalService proposals;
    private final SettingsService settings;
    private final UserLabels userLabels;
    private final JsonSupport json;

    public PollsAdminController(PollService polls, ProposalService proposals, SettingsService settings,
                                UserLabels userLabels, JsonSupport json) {
        this.polls = polls;
        this.proposals = proposals;
        this.settings = settings;
        this.userLabels = userLabels;
        this.json = json;
    }

    // === 投票 ===

    @PluginHttpEndpoint(method = "GET", path = "/admin/polls", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse list(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            var result = polls.queryAdmin(HttpSupport.first(request, "keyword"),
                    HttpSupport.first(request, "status"),
                    HttpSupport.pageParam(request), HttpSupport.sizeParam(request, 20));
            long now = System.currentTimeMillis();
            return PluginHttpResponse.ok(Map.of(
                    "records", result.records().stream()
                            .map(poll -> Views.summaryView(poll, poll.acceptingVotes(now))).toList(),
                    "total", result.total()));
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/polls", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse create(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            PollPayload payload = json.read(request.body(), PollPayload.class);
            Poll poll = polls.create(payload);
            return PluginHttpResponse.ok(Views.detailView(poll, poll.acceptingVotes(System.currentTimeMillis()),
                    true, List.of()));
        });
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/polls/{id}", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse detail(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            Poll poll = polls.require(HttpSupport.segmentAfter(request.path(), "polls"));
            return PluginHttpResponse.ok(Views.detailView(poll, poll.acceptingVotes(System.currentTimeMillis()),
                    true, List.of()));
        });
    }

    @PluginHttpEndpoint(method = "PUT", path = "/admin/polls/{id}", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse update(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            Poll poll = polls.update(HttpSupport.segmentAfter(request.path(), "polls"),
                    json.read(request.body(), PollPayload.class));
            return PluginHttpResponse.ok(Views.detailView(poll, poll.acceptingVotes(System.currentTimeMillis()),
                    true, List.of()));
        });
    }

    @PluginHttpEndpoint(method = "DELETE", path = "/admin/polls/{id}", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse delete(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            polls.delete(HttpSupport.segmentAfter(request.path(), "polls"));
            return PluginHttpResponse.ok(Map.of("deleted", true));
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/polls/{id}/close", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse close(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            Poll poll = polls.close(HttpSupport.segmentAfter(request.path(), "polls"));
            return PluginHttpResponse.ok(Views.detailView(poll, false, true, List.of()));
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/polls/{id}/reopen", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse reopen(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            Poll poll = polls.reopen(HttpSupport.segmentAfter(request.path(), "polls"));
            return PluginHttpResponse.ok(Views.detailView(poll, poll.acceptingVotes(System.currentTimeMillis()),
                    true, List.of()));
        });
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/polls/{id}/results", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse results(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            Poll poll = polls.require(HttpSupport.segmentAfter(request.path(), "polls"));
            return PluginHttpResponse.ok(Views.resultsView(poll, polls.currentOptions(poll)));
        });
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/polls/{id}/ballots", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse ballots(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            String pollId = HttpSupport.segmentAfter(request.path(), "polls");
            Poll poll = polls.require(pollId);
            boolean revealNames = poll.showVoterNames()
                    || "true".equalsIgnoreCase(HttpSupport.first(request, "reveal"));
            List<Map<String, Object>> records = polls.listBallots(pollId).stream()
                    .map(ballot -> ballotView(ballot, revealNames))
                    .toList();            return PluginHttpResponse.ok(Map.of("records", records, "total", records.size()));
        });
    }

    // === 提案 ===

    @PluginHttpEndpoint(method = "GET", path = "/admin/proposals", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse proposalList(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            var result = proposals.queryAdmin(HttpSupport.first(request, "status"),
                    HttpSupport.first(request, "keyword"),
                    HttpSupport.pageParam(request), HttpSupport.sizeParam(request, 20));
            return PluginHttpResponse.ok(Map.of(
                    "records", result.records().stream()
                            .map(proposal -> Views.proposalView(proposal, userLabels.label(proposal.proposerId())))
                            .toList(),
                    "total", result.total()));
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/proposals/{id}/approve", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse approve(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            String id = HttpSupport.segmentAfter(request.path(), "proposals");
            var body = json.readTree(request.body());
            Integer days = body.has("endDays") && body.get("endDays").isInt() ? body.get("endDays").asInt()
                    : body.has("durationDays") && body.get("durationDays").isInt() ? body.get("durationDays").asInt()
                    : null;
            String reviewer = request.principal() == null || request.principal().userId() == null
                    ? "admin" : String.valueOf(request.principal().userId());
            Map<String, Object> result = proposals.approve(id, reviewer, days);
            return PluginHttpResponse.ok(result);
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/proposals/{id}/reject", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse reject(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            String id = HttpSupport.segmentAfter(request.path(), "proposals");
            var body = json.readTree(request.body());
            String reason = body.path("reason").asText("");
            String reviewer = request.principal() == null || request.principal().userId() == null
                    ? "admin" : String.valueOf(request.principal().userId());
            var rejected = proposals.reject(id, reviewer, reason);
            return PluginHttpResponse.ok(Map.of("success", true,
                    "proposal", Views.proposalView(rejected, userLabels.label(rejected.proposerId()))));
        });
    }

    // === 设置 ===

    @PluginHttpEndpoint(method = "GET", path = "/admin/settings/schema", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse settingsSchema(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(settings.schema()));
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/settings", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse settingsRead(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(Map.of("values", settings.effective())));
    }

    @PluginHttpEndpoint(method = "PUT", path = "/admin/settings", permission = PollsPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse settingsUpdate(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            var body = json.readTree(request.body());
            Map<String, Object> patch = new LinkedHashMap<>();
            body.fields().forEachRemaining(entry -> {
                com.fasterxml.jackson.databind.JsonNode value = entry.getValue();
                if (value == null || value.isNull()) {
                    return;
                }
                patch.put(entry.getKey(), switch (value.getNodeType()) {
                    case BOOLEAN -> value.asBoolean();
                    case NUMBER -> value.asInt();
                    case ARRAY -> {
                        List<String> items = new java.util.ArrayList<>();
                        value.forEach(item -> items.add(item.asText("")));
                        yield items;
                    }
                    default -> value.asText("");
                });
            });
            Map<String, Object> saved = settings.update(patch);
            return PluginHttpResponse.ok(Map.of("values", saved));
        });
    }

    private Map<String, Object> ballotView(Ballot ballot, boolean revealName) {
        String label = resolveLabel(ballot.voterKey());
        Map<String, Object> view = new LinkedHashMap<>(Views.voterView(ballot, label));
        view.put("voterKey", ballot.voterKey());
        if (!revealName) {
            view.remove("voterLabel");
        }
        view.put("ipFingerprint", ballot.ipHash());
        return view;
    }

    /** 优先用票根里记录的展示名，旧数据没有时按当前用户信息解析。 */
    private String resolveLabel(String voterKey) {
        return userLabels.label(voterKey);
    }
}
