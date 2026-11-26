package online.yudream.plugin.qqbotautomation.interfaces.http;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.qqbotautomation.application.dto.ActivityPolicy;
import online.yudream.plugin.qqbotautomation.application.service.ActivityPolicyService;
import online.yudream.plugin.qqbotautomation.application.service.GroupActivityService;
import online.yudream.plugin.qqbotautomation.application.service.GroupAliasService;
import online.yudream.plugin.qqbotautomation.infrastructure.activity.ActivityDirectory;
import online.yudream.plugin.qqbotautomation.interfaces.support.JsonSupport;

import java.util.List;
import java.util.Map;

/** 所有接口均为独立 admin 面；群号、成员号只接受字符串并核验所属连接。 */
public final class ActivityAdminHttpFacade {
    private final ActivityPolicyService policies;
    private final GroupActivityService activity;
    private final ActivityDirectory directory;
    private final GroupAliasService aliases;

    public ActivityAdminHttpFacade(ActivityPolicyService policies, GroupActivityService activity,
                                   ActivityDirectory directory, GroupAliasService aliases) {
        this.policies = policies; this.activity = activity; this.directory = directory; this.aliases = aliases;
    }

    public PluginHttpResponse connections() { return PluginHttpResponse.ok(directory.connections()); }

    public PluginHttpResponse groups(PluginHttpRequest request) {
        String connection = query(request, "connectionId");
        directory.connection(connection);
        return PluginHttpResponse.ok(aliases.list(connection));
    }

    public PluginHttpResponse policy(PluginHttpRequest request) {
        var target = target(request, true);
        return PluginHttpResponse.ok(policyView(target.connectionId(), target.channelId()));
    }

    public PluginHttpResponse savePolicy(PluginHttpRequest request) {
        var policy = JsonSupport.read(request.body(), ActivityPolicy.class);
        requireTarget(policy.connectionId(), policy.channelId(), true);
        activity.requireKnownMembers(policy);
        return PluginHttpResponse.ok(policies.save(policy));
    }

    public PluginHttpResponse inherit(PluginHttpRequest request) {
        var target = target(request, false);
        policies.inherit(target.connectionId(), target.channelId());
        return PluginHttpResponse.ok(policyView(target.connectionId(), target.channelId()));
    }

    public PluginHttpResponse members(PluginHttpRequest request) {
        var target = target(request, false);
        String status = query(request, "status");
        if (!List.of("", "ACTIVE", "INACTIVE", "UNOBSERVED").contains(status)) throw new IllegalArgumentException("成员状态无效");
        return PluginHttpResponse.ok(activity.page(target.connectionId(), target.channelId(), query(request, "keyword"), status,
                number(request, "page", 1), number(request, "size", 10)));
    }

    public PluginHttpResponse memberOptions(PluginHttpRequest request) {
        var target = target(request, true);
        return PluginHttpResponse.ok(activity.options(target.connectionId(), target.channelId(), query(request, "keyword"),
                number(request, "page", 1), number(request, "size", 10)));
    }

    public PluginHttpResponse sync(PluginHttpRequest request) {
        var target = JsonSupport.read(request.body(), Target.class);
        requireTarget(target.connectionId(), target.channelId(), false);
        var result = activity.synchronize(target.connectionId(), target.channelId());
        return PluginHttpResponse.ok(Map.of("syncedAt", java.time.Instant.ofEpochMilli(result.syncedAt()).toString()));
    }

    public PluginHttpResponse alias(PluginHttpRequest request) {
        var body = JsonSupport.read(request.body(), AliasRequest.class);
        requireTarget(body.connectionId(), body.channelId(), false);
        if (body.userId() == null || body.userId().isBlank()) throw new IllegalArgumentException("请选择群成员");
        activity.alias(body.connectionId(), body.channelId(), body.userId(), body.alias());
        return PluginHttpResponse.ok(Map.of("saved", true));
    }

    public PluginHttpResponse clear(PluginHttpRequest request) {
        var target = target(request, false);
        return PluginHttpResponse.ok(Map.of("deleted", activity.clear(target.connectionId(), target.channelId())));
    }

    public PluginHttpResponse runs(PluginHttpRequest request) {
        var target = target(request, false);
        return PluginHttpResponse.ok(activity.runs(target.connectionId(), target.channelId(), number(request, "page", 1), number(request, "size", 10)));
    }

    public PluginHttpResponse broadcast(PluginHttpRequest request) {
        var target = JsonSupport.read(request.body(), Target.class);
        requireTarget(target.connectionId(), target.channelId(), false);
        return PluginHttpResponse.ok(activity.broadcast(target.connectionId(), target.channelId()));
    }

    public PluginHttpResponse reset(PluginHttpRequest request) {
        var target = JsonSupport.read(request.body(), Target.class);
        requireTarget(target.connectionId(), target.channelId(), false);
        activity.reset(target.connectionId(), target.channelId());
        return PluginHttpResponse.ok(Map.of("reset", true));
    }

    private Target target(PluginHttpRequest request, boolean defaultAllowed) {
        var target = new Target(query(request, "connectionId"), query(request, "channelId"));
        requireTarget(target.connectionId(), target.channelId(), defaultAllowed);
        return target;
    }

    private Map<String, Object> policyView(String connectionId, String channelId) {
        Map<String, Object> result = new java.util.LinkedHashMap<>(policies.view(connectionId, channelId));
        result.put("memberLabels", activity.memberLabels(policies.resolve(connectionId, channelId)));
        return result;
    }

    private void requireTarget(String connectionId, String channelId, boolean defaultAllowed) {
        directory.connection(connectionId);
        if (channelId != null && !channelId.isBlank()) directory.requireGroup(connectionId, channelId);
        else if (!defaultAllowed) throw new IllegalArgumentException("请选择群聊");
    }

    private static String query(PluginHttpRequest request, String key) {
        var values = request.query().get(key);
        return values == null || values.isEmpty() || values.getFirst() == null ? "" : values.getFirst();
    }

    private static int number(PluginHttpRequest request, String key, int fallback) {
        try { return Integer.parseInt(query(request, key)); }
        catch (NumberFormatException exception) { return fallback; }
    }

    public record Target(String connectionId, String channelId) { }
    public record AliasRequest(String connectionId, String channelId, String userId, String alias) { }
}
