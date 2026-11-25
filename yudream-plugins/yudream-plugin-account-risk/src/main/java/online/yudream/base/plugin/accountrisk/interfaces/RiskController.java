package online.yudream.base.plugin.accountrisk.interfaces;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.accountrisk.api.AccountRiskApi;
import online.yudream.base.plugin.accountrisk.bootstrap.AccountRiskPlugin;
import online.yudream.base.plugin.accountrisk.application.RiskService;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;

import java.util.List;
import java.util.Map;

public final class RiskController {
    private final RiskService service;
    private final ObjectMapper mapper = new ObjectMapper();

    public RiskController(RiskService service) { this.service = service; }

    @PluginHttpEndpoint(method = "GET", path = "/me/status", permission = AccountRiskPlugin.USE_PERMISSION)
    public PluginHttpResponse status(PluginHttpRequest request) {
        return PluginHttpResponse.ok(view(service.decision(userId(request))));
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/assess/{userId}", permission = AccountRiskPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse assess(PluginHttpRequest request) {
        try {
            String target = lastSegment(request.path());
            Map<String, Object> body = body(request);
            return PluginHttpResponse.ok(view(service.assess(target, body)));
        } catch (RuntimeException error) {
            return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", error.getMessage()));
        }
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/mark/{userId}", permission = AccountRiskPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse mark(PluginHttpRequest request) {
        try {
            String target = lastSegment(request.path());
            Map<String, Object> body = body(request);
            service.mark(target, String.valueOf(body.getOrDefault("status", "")),
                    String.valueOf(body.getOrDefault("reason", "")), userId(request));
            return PluginHttpResponse.ok(view(service.decision(target)));
        } catch (RuntimeException error) {
            return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", error.getMessage()));
        }
    }

    private static Map<String, Object> view(AccountRiskApi.Decision decision) {
        return Map.of("userId", decision.userId(), "status", decision.status(), "score", decision.score(),
                "signals", decision.signals(), "assessedAt", decision.assessedAt());
    }

    private Map<String, Object> body(PluginHttpRequest request) {
        try { return mapper.readValue(request.body(), new TypeReference<>() {}); }
        catch (Exception error) { throw new IllegalArgumentException("请求体必须是 JSON 对象"); }
    }

    private static String userId(PluginHttpRequest request) {
        PluginPrincipal principal = request.principal();
        if (principal == null || principal.userId() == null) throw new IllegalStateException("请先登录");
        return String.valueOf(principal.userId());
    }

    private static String lastSegment(String path) {
        String[] parts = path == null ? new String[0] : path.split("/");
        if (parts.length == 0) throw new IllegalArgumentException("缺少 userId");
        return java.net.URLDecoder.decode(parts[parts.length - 1], java.nio.charset.StandardCharsets.UTF_8);
    }
}
