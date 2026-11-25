package online.yudream.base.plugin.accountidentity.interfaces;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.accountidentity.api.AccountIdentityApi.IdentityLink;
import online.yudream.base.plugin.accountidentity.application.IdentityService;
import online.yudream.base.plugin.accountidentity.application.IdentitySettings;
import online.yudream.base.plugin.accountidentity.bootstrap.AccountIdentityPlugin;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class IdentityController {
    private final IdentityService service;
    private final IdentitySettings settings;
    private final ObjectMapper mapper = new ObjectMapper();

    public IdentityController(IdentityService service, IdentitySettings settings) {
        this.service = service;
        this.settings = settings;
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/meta", permission = AccountIdentityPlugin.USE_PERMISSION)
    public PluginHttpResponse meta() {
        return PluginHttpResponse.ok(Map.of(
                "claimCodeAvailable", settings.bridgeConfigured(),
                "identityTypes", List.of("qq", "bilibili", "official-minecraft", "skin-profile", "offline-profile")
        ));
    }

    @PluginHttpEndpoint(method = "GET", path = "/me/links", permission = AccountIdentityPlugin.USE_PERMISSION)
    public PluginHttpResponse links(PluginHttpRequest request) {
        return guard(() -> PluginHttpResponse.ok(Map.of("records", service.list(userId(request)))));
    }

    @PluginHttpEndpoint(method = "POST", path = "/me/claim/start", permission = AccountIdentityPlugin.USE_PERMISSION)
    public PluginHttpResponse startClaim(PluginHttpRequest request) {
        return guard(() -> {
            Map<String, Object> body = body(request);
            long ttl = number(body.get("ttlSeconds"), 600);
            if (!settings.bridgeConfigured()) throw new IllegalStateException("游戏认领桥尚未配置，请联系管理员");
            var claim = service.issueClaim(userId(request), ttl);
            return sensitiveJson(200, Map.of("code", claim.code(), "expiresAt", claim.expiresAt()));
        });
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/settings", permission = AccountIdentityPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse settings() {
        return PluginHttpResponse.ok(settings.view());
    }

    @PluginHttpEndpoint(method = "PUT", path = "/admin/settings", permission = AccountIdentityPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse saveSettings(PluginHttpRequest request) {
        return guard(() -> {
            Map<String, Object> patch = body(request);
            if (Boolean.TRUE.equals(patch.get("clearBridgeToken"))) settings.updateBridgeToken("");
            else if (patch.get("bridgeToken") instanceof String token && !token.isBlank()) settings.updateBridgeToken(token);
            return PluginHttpResponse.ok(settings.view());
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/bridge/claim/consume", wrapResult = false)
    public PluginHttpResponse consumeBridgeClaim(PluginHttpRequest request) {
        try {
            if (!settings.matches(header(request, "X-Identity-Bridge-Token"))) {
                return sensitiveJson(401, Map.of("error", "invalid-bridge-token", "message", "桥接令牌无效"));
            }
            Map<String, Object> body = body(request);
            if (body.containsKey("type") || body.containsKey("provider")) {
                throw new IllegalArgumentException("YGLogin 桥只允许关联 YGLogin 档案");
            }
            var link = service.consumeClaim(
                    text(body, "code"), "offline-profile", "yglogin", text(body, "externalId"),
                    text(body, "label"), "yglogin", text(body, "expectedUserId"));
            return sensitiveJson(200, Map.of(
                    "userId", link.userId(), "identityId", link.id(), "type", link.type(),
                    "provider", link.provider(), "externalId", link.externalId()));
        } catch (IllegalArgumentException | IllegalStateException exception) {
            return sensitiveJson(400, Map.of("error", "claim-failed", "message", exception.getMessage()));
        }
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/links", permission = AccountIdentityPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse adminLinks(PluginHttpRequest request) {
        return guard(() -> {
            int page = (int) number(request.query().getOrDefault("page", List.of("1")).getFirst(), 1);
            int size = (int) number(request.query().getOrDefault("size", List.of("20")).getFirst(), 20);
            String keyword = request.query().getOrDefault("keyword", List.of("")).getFirst();
            return PluginHttpResponse.ok(service.adminPage(page, size, keyword));
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/import", permission = AccountIdentityPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse importLinks(PluginHttpRequest request) {
        return guard(() -> {
            Map<String, Object> body = body(request);
            Object records = body.get("records");
            if (!(records instanceof List<?> list)) throw new IllegalArgumentException("records 必须是数组");
            if (list.size() > 1000 || list.stream().anyMatch(item -> !(item instanceof Map))) {
                throw new IllegalArgumentException("records 最多 1000 条，每条必须是 JSON 对象");
            }
            List<Map<String, Object>> parsed = list.stream()
                    .map(item -> (Map<String, Object>) item).toList();
            return PluginHttpResponse.ok(service.importLinks(parsed, userId(request)));
        });
    }

    @PluginHttpEndpoint(method = "DELETE", path = "/admin/links/{id}", permission = AccountIdentityPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse unlink(PluginHttpRequest request) {
        return guard(() -> {
            String id = lastSegment(request.path());
            Map<String, Object> body = body(request);
            service.adminUnlink(id, userId(request), String.valueOf(body.getOrDefault("reason", "管理员解绑")));
            return PluginHttpResponse.ok(Map.of("unlinked", true));
        });
    }

    private static String text(Map<String, Object> body, String name) {
        Object value = body.get(name);
        if (value == null) return "";
        if (!(value instanceof String text) || text.length() > 256) throw new IllegalArgumentException(name + " 格式无效");
        return text.trim();
    }

    private static String header(PluginHttpRequest request, String name) {
        for (Map.Entry<String, List<String>> entry : request.headers().entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name) && !entry.getValue().isEmpty()) return entry.getValue().getFirst();
        }
        return "";
    }

    private static String userId(PluginHttpRequest request) {
        PluginPrincipal principal = request.principal();
        if (principal == null || principal.userId() == null) throw new IllegalStateException("请先登录");
        return String.valueOf(principal.userId());
    }

    private Map<String, Object> body(PluginHttpRequest request) {
        try {
            if (request.body() == null || request.body().isBlank()) return Map.of();
            return mapper.readValue(request.body(), new TypeReference<>() {});
        } catch (Exception exception) {
            throw new IllegalArgumentException("请求体必须是 JSON 对象");
        }
    }

    private static long number(Object value, long fallback) {
        if (value instanceof Number number) return number.longValue();
        try { return value == null ? fallback : Long.parseLong(String.valueOf(value)); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private static String lastSegment(String path) {
        String[] segments = path == null ? new String[0] : path.split("/");
        if (segments.length == 0) throw new IllegalArgumentException("缺少身份 ID");
        return java.net.URLDecoder.decode(segments[segments.length - 1], java.nio.charset.StandardCharsets.UTF_8);
    }

    private static PluginHttpResponse sensitiveJson(int status, Map<String, Object> body) {
        return new PluginHttpResponse(status, Map.of("Cache-Control", "no-store"), "application/json", body, false);
    }

    private static PluginHttpResponse guard(java.util.function.Supplier<PluginHttpResponse> action) {
        try { return action.get(); }
        catch (IllegalArgumentException | IllegalStateException exception) {
            return sensitiveJson(400, Map.of("code", 400, "message", exception.getMessage()));
        }
    }
}
