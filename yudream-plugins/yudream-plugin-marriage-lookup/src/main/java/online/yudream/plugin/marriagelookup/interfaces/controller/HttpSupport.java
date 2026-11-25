package online.yudream.plugin.marriagelookup.interfaces.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.marriagelookup.domain.MarriageException;

final class HttpSupport {
    private HttpSupport() {}

    static PluginHttpResponse guard(Supplier<PluginHttpResponse> action) {
        try {
            return action.get();
        } catch (MarriageException e) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", e.code());
            error.put("message", e.getMessage());
            return PluginHttpResponse.json(e.status(), error);
        } catch (RuntimeException e) {
            return PluginHttpResponse.json(503, Map.of("code", "STORAGE_UNAVAILABLE",
                    "message", "婚契快照存储暂不可用，请稍后重试"));
        }
    }

    static String query(PluginHttpRequest request, String key) {
        Map<String, List<String>> query = request.query();
        List<String> values = query == null ? null : query.get(key);
        if (values == null || values.size() != 1) return null;
        return values.getFirst();
    }

    static String segment(PluginHttpRequest request, String prefix) {
        String path = request.path();
        int offset = path == null ? -1 : path.lastIndexOf(prefix);
        if (offset < 0) throw new MarriageException(400, "INVALID_PATH", "路径参数缺失");
        String value = path.substring(offset + prefix.length());
        if (value.isEmpty() || value.contains("/") || value.contains("%")) {
            throw new MarriageException(400, "INVALID_PATH", "路径参数无效");
        }
        return value;
    }

    static int limit(PluginHttpRequest request, int fallback, int maximum) {
        String value = query(request, "limit");
        if (value == null || value.isBlank()) return fallback;
        if (!value.matches("[0-9]{1,4}")) throw new MarriageException(400, "INVALID_LIMIT", "limit 必须为正整数");
        int parsed = Integer.parseInt(value);
        if (parsed < 1 || parsed > maximum) throw new MarriageException(400, "INVALID_LIMIT", "limit 超出有效范围");
        return parsed;
    }
}
