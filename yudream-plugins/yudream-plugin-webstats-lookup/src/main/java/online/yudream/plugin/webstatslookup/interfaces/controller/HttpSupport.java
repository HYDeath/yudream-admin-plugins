package online.yudream.plugin.webstatslookup.interfaces.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.webstatslookup.domain.StatsException;

final class HttpSupport {
    private HttpSupport() {}

    static PluginHttpResponse guard(Supplier<PluginHttpResponse> action) {
        try {
            return action.get();
        } catch (StatsException e) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", e.code());
            error.put("message", e.getMessage());
            return PluginHttpResponse.json(e.status(), error);
        } catch (RuntimeException e) {
            return PluginHttpResponse.json(503, Map.of("code", "STORAGE_UNAVAILABLE",
                    "message", "排行榜快照存储暂不可用，请稍后重试"));
        }
    }

    static String query(PluginHttpRequest request, String key) {
        Map<String, List<String>> query = request.query();
        List<String> values = query == null ? null : query.get(key);
        return values == null || values.size() != 1 ? null : values.getFirst();
    }

    static int limit(PluginHttpRequest request, int fallback, int maximum) {
        String value = query(request, "limit");
        if (value == null || value.isBlank()) return fallback;
        if (!value.matches("[0-9]{1,4}")) throw new StatsException(400, "INVALID_LIMIT", "limit 必须为正整数");
        int parsed = Integer.parseInt(value);
        if (parsed < 1 || parsed > maximum) throw new StatsException(400, "INVALID_LIMIT", "limit 超出有效范围");
        return parsed;
    }
}
