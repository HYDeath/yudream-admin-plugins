package online.yudream.plugin.websitecontent.interfaces.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.websitecontent.domain.ContentException;

final class HttpSupport {
    private HttpSupport() {}

    static PluginHttpResponse guard(Supplier<PluginHttpResponse> action) {
        try {
            return action.get();
        } catch (ContentException e) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", e.code());
            error.put("message", e.getMessage());
            error.put("details", e.details());
            return PluginHttpResponse.json(e.status(), error);
        } catch (RuntimeException e) {
            return PluginHttpResponse.json(503, Map.of("code", "STORAGE_UNAVAILABLE",
                    "message", "文档存储暂不可用，请稍后重试"));
        }
    }

    static String segment(PluginHttpRequest request, String prefix) {
        String path = request.path();
        int offset = path == null ? -1 : path.lastIndexOf(prefix);
        if (offset < 0) throw new ContentException(400, "INVALID_PATH", "路径参数缺失");
        String value = path.substring(offset + prefix.length());
        if (value.isEmpty() || value.contains("/") || value.contains("%")) {
            throw new ContentException(400, "INVALID_PATH", "路径参数无效");
        }
        return value;
    }

    static int positiveInt(PluginHttpRequest request, String key, int fallback) {
        Map<String, List<String>> query = request.query();
        List<String> values = query == null ? null : query.get(key);
        if (values == null) return fallback;
        if (values.size() != 1 || values.getFirst() == null || !values.getFirst().matches("[0-9]{1,10}")) {
            throw new ContentException(400, "INVALID_PAGE", key + " 必须是单个正整数");
        }
        try {
            int value = Integer.parseInt(values.getFirst());
            if (value < 1) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException e) {
            throw new ContentException(400, "INVALID_PAGE", key + " 超出有效范围");
        }
    }
}
