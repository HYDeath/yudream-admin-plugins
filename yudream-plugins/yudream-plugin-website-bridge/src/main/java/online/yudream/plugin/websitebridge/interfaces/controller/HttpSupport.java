package online.yudream.plugin.websitebridge.interfaces.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.websitebridge.domain.BridgeException;

final class HttpSupport {
    private HttpSupport() {}

    static PluginHttpResponse guard(Supplier<PluginHttpResponse> action) {
        try {
            return action.get();
        } catch (BridgeException e) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", e.code());
            error.put("message", e.getMessage());
            return PluginHttpResponse.json(e.status(), error);
        } catch (RuntimeException e) {
            return PluginHttpResponse.json(503, Map.of("code", "STORAGE_UNAVAILABLE",
                    "message", "站点桥接存储暂不可用，请稍后重试"));
        }
    }

    static String query(PluginHttpRequest request, String key) {
        Map<String, List<String>> query = request.query();
        List<String> values = query == null ? null : query.get(key);
        return values == null || values.size() != 1 ? null : values.getFirst();
    }
}
