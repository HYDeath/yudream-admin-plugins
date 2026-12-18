package online.yudream.plugin.qqrobot.interfaces.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.qqrobot.application.service.UnionProbeService;
import online.yudream.plugin.qqrobot.bootstrap.QqRobotPlugin;

import java.util.Map;

/** 后台：unionid 比对的开关与结果。 */
public final class UnionProbeController {
    private final UnionProbeService probe;

    public UnionProbeController(UnionProbeService probe) {
        this.probe = probe;
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/union-probe", permission = QqRobotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse report() {
        return PluginHttpResponse.ok(probe.report());
    }

    @PluginHttpEndpoint(method = "PUT", path = "/admin/union-probe", permission = QqRobotPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse update(PluginHttpRequest request) {
        try {
            var body = new ObjectMapper().readTree(request.body() == null || request.body().isBlank() ? "{}" : request.body());
            return PluginHttpResponse.ok(probe.update(body.path("enabled").asBoolean(false), body.path("clear").asBoolean(false)));
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", "提交内容格式错误"));
        }
    }
}
