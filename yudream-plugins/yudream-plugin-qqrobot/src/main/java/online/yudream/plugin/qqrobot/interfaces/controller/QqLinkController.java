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

/** 官网「关联 QQ 群」：发码、查看进度、确认是本人；以及后台的退群处理记录。 */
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
        return guard(() -> links.issue(owner(request)));
    }

    /** 旧官网页面用的地址，返回同一种验证码；同样需要在官网确认后才生效。 */
    @PluginHttpEndpoint(method = "POST", path = "/me/alts/identity-code", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse identityCode(PluginHttpRequest request) {
        return code(request);
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/qq-link/confirm", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse confirm(PluginHttpRequest request) {
        return guard(() -> links.confirm(owner(request), claim(request)));
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/qq-link/reject", permission = "plugin:qqrobot:my-accounts")
    public PluginHttpResponse reject(PluginHttpRequest request) {
        return guard(() -> links.reject(owner(request), claim(request)));
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/group-leaves", permission = QqRobotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse leaves() {
        return guard(() -> Map.of("records", leaves.recent()));
    }

    private static Long owner(PluginHttpRequest request) {
        if (request.principal() == null || request.principal().userId() == null) throw new QqRobotException(401, "请先登录");
        return request.principal().userId();
    }

    private String claim(PluginHttpRequest request) {
        try {
            return json.readTree(request.body() == null || request.body().isBlank() ? "{}" : request.body()).path("claimId").asText("");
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
