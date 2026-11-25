package online.yudream.plugin.qqrobot.interfaces.controller;

import java.util.Map;
import java.util.function.Supplier;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.qqrobot.application.service.QqRobotException;
import online.yudream.plugin.qqrobot.application.service.WebsiteGameBinding;
import online.yudream.plugin.qqrobot.bridge.BridgeHub;

public final class MyAltController {
    private final WebsiteGameBinding website;
    private final BridgeHub bridge;
    private final ObjectMapper json = new ObjectMapper();

    public MyAltController(WebsiteGameBinding website, BridgeHub bridge) {
        this.website = website;
        this.bridge = bridge;
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/alts", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse options(PluginHttpRequest request) {
        return guard(() -> website.options(owner(request)));
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/alts/bind", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse bind(PluginHttpRequest request) {
        return guard(() -> {
            Long owner = owner(request);
            bridge.bindSiteAlt(owner, player(request));
            return website.options(owner);
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/alts/unbind", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse unbind(PluginHttpRequest request) {
        return guard(() -> {
            Long owner = owner(request);
            bridge.unlinkSiteAlt(owner, player(request));
            return website.options(owner);
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/alts/identity-code", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse identityCode(PluginHttpRequest request, online.yudream.base.plugin.spi.core.PluginContext context) {
        return guard(() -> {
            var code = context.framework().qqBindings().issue(owner(request));
            return Map.of("code", code.code(), "expiresAt", code.expiresAt().toString());
        });
    }

    private static Long owner(PluginHttpRequest request) {
        if (request.principal() == null || request.principal().userId() == null)
            throw new QqRobotException(401, "请先登录");
        return request.principal().userId();
    }

    private String player(PluginHttpRequest request) {
        try {
            var node = json.readTree(request.body() == null || request.body().isBlank() ? "{}" : request.body()).path("player");
            if (node.isTextual() && !node.asText().isBlank()) return node.asText().trim();
        } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException ignored) { }
        throw QqRobotException.badRequest("请选择一个游戏角色");
    }

    private static PluginHttpResponse guard(Supplier<Map<String,Object>> operation) {
        try { return PluginHttpResponse.ok(operation.get()); }
        catch (QqRobotException error) {
            return PluginHttpResponse.rawJson(error.status(), Map.of("code", error.status(), "message", error.getMessage()));
        }
    }
}
