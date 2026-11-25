package online.yudream.plugin.litebansquery.interfaces.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.litebansquery.domain.SnapshotException;

final class HttpSupport {
    private HttpSupport() {}

    static PluginHttpResponse guard(Supplier<PluginHttpResponse> action) {
        try {
            return action.get();
        } catch (SnapshotException e) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", e.code());
            error.put("message", e.getMessage());
            error.put("details", e.details());
            return PluginHttpResponse.rawJson(e.status(), error);
        } catch (RuntimeException e) {
            return PluginHttpResponse.rawJson(503, Map.of("code", "STORAGE_UNAVAILABLE",
                    "message", "快照文档存储暂不可用，请稍后重试"));
        }
    }

    static String query(PluginHttpRequest request, String key, boolean required) {
        Map<String, List<String>> query = request.query();
        List<String> values = query == null ? null : query.get(key);
        if (values == null) {
            if (required) throw new SnapshotException(400, "INVALID_QUERY", key + " 必须提供");
            return null;
        }
        if (values.size() != 1 || values.getFirst() == null) {
            throw new SnapshotException(400, "INVALID_QUERY", key + " 必须是单个值");
        }
        return values.getFirst();
    }

    static int positiveInt(PluginHttpRequest request, String key, int fallback, int maximum) {
        String value = query(request, key, false);
        if (value == null) return fallback;
        if (!value.matches("[0-9]{1,10}")) {
            throw new SnapshotException(400, "INVALID_PAGE", key + " 必须为正整数");
        }
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < 1 || parsed > maximum) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException e) {
            throw new SnapshotException(400, "INVALID_PAGE", key + " 超出有效范围");
        }
    }
}
