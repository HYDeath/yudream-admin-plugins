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
            return error(e.status(), e.getMessage(), error);
        } catch (RuntimeException e) {
            String message = "文档存储暂不可用，请稍后重试";
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("code", "STORAGE_UNAVAILABLE");
            error.put("message", message);
            return error(503, message, error);
        }
    }

    /**
     * 宿主错误信封：外层 code 与 HTTP 状态一致、message 为错误文本，业务错误码保留在 data.code。
     * 使用 rawJson 避免宿主把错误再包成 {code:200,message:"操作成功"}。
     */
    static PluginHttpResponse error(int status, String message, Map<String, Object> data) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("code", status);
        envelope.put("message", message);
        envelope.put("data", data);
        envelope.put("timestamp", String.valueOf(System.currentTimeMillis()));
        return PluginHttpResponse.rawJson(status, envelope);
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
