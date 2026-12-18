package online.yudream.plugin.qqrobot.interfaces.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.qqrobot.application.service.GroupLeaveService;
import online.yudream.plugin.qqrobot.application.service.QqLinkService;
import online.yudream.plugin.qqrobot.application.service.QqRobotException;
import online.yudream.plugin.qqrobot.bootstrap.QqRobotPlugin;

import java.util.Map;
import java.util.function.Supplier;

/** 官网「关联 QQ 群」：发码、查看状态、解除误关联；以及后台的退群处理记录与猜码限制。 */
public final class QqLinkController {
    private final QqLinkService links;
    private final GroupLeaveService leaves;
    private final ObjectMapper json = new ObjectMapper();

    public QqLinkController(QqLinkService links, GroupLeaveService leaves) {
        this.links = links;
        this.leaves = leaves;
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/qq-link", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse status(PluginHttpRequest request) {
        return guard(() -> links.status(owner(request)));
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/qq-link/code", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse code(PluginHttpRequest request) {
        return guard(() -> links.issue(owner(request), body(request).path("renew").asBoolean(false)));
    }

    /** 旧官网页面用的地址，返回同一种验证码。 */
    @PluginHttpEndpoint(method = "POST", path = "/me/alts/identity-code", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse identityCode(PluginHttpRequest request) {
        return code(request);
    }

    /** 「不是我，解除」：撤销 24 小时内刚建立的一条关联。 */
    @PluginHttpEndpoint(method = "POST", path = "/me/qq-link/undo", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse undo(PluginHttpRequest request) {
        return guard(() -> links.undo(owner(request), body(request).path("linkId").asText("")));
    }

    /** 旧官网页面的「是我 / 不是我」：现在填对验证码即关联，这两个地址只返回当前状态。 */
    @PluginHttpEndpoint(method = "POST", path = "/me/qq-link/confirm", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse confirm(PluginHttpRequest request) {
        return status(request);
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/qq-link/reject", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse reject(PluginHttpRequest request) {
        return status(request);
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/group-leaves", permission = QqRobotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse leaves() {
        return guard(() -> Map.of("records", leaves.recent()));
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/link-guard", permission = QqRobotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse guardState() {
        return guard(links::guard);
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/link-guard/reset", permission = QqRobotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse resetGuard() {
        return guard(links::resetGuard);
    }

    private static Long owner(PluginHttpRequest request) {
        if (request.principal() == null || request.principal().userId() == null) throw new QqRobotException(401, "请先登录");
        return request.principal().userId();
    }

    private com.fasterxml.jackson.databind.JsonNode body(PluginHttpRequest request) {
        try {
            return json.readTree(request.body() == null || request.body().isBlank() ? "{}" : request.body());
        } catch (JsonProcessingException error) {
            throw QqRobotException.badRequest("提交内容格式错误");
        }
    }

    private static PluginHttpResponse guard(Supplier<Map<String, Object>> operation) {
        try {
            return PluginHttpResponse.ok(operation.get());
        } catch (QqRobotException error) {
            return PluginHttpResponse.rawJson(error.status(), Map.of("code", error.status(), "message", error.getMessage()));
        }
    }
}
