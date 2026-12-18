package online.yudream.base.plugin.bilibilitriple.interfaces;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.function.Supplier;
import online.yudream.base.plugin.bilibilitriple.risk.BiliFailure;
import online.yudream.base.plugin.spi.http.*;

final class HttpSupport {
    private static final ObjectMapper JSON = new ObjectMapper();
    static Map<String,Object> body(PluginHttpRequest request) {
        try {
            var node = JSON.readTree(request.body());
            if (node == null || !node.isObject()) throw new IllegalArgumentException("请提交 JSON 对象");
            return JSON.convertValue(node, new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() { });
        } catch (java.io.IOException e) { throw new IllegalArgumentException("请求体无效"); }
    }
    static String user(PluginHttpRequest request) {
        if (request.principal() == null || request.principal().userId() == null) throw new BiliFailure("login", 401, "请先登录", 0);
        return request.principal().userId().toString();
    }
    static String query(PluginHttpRequest request, String key) { return request.query().getOrDefault(key, List.of("")).stream().findFirst().orElse(""); }
    static int integer(PluginHttpRequest request, String key, int fallback, int max) {
        try { return Math.max(1, Math.min(max, Integer.parseInt(query(request, key)))); } catch (NumberFormatException e) { return fallback; }
    }
    static String target(PluginHttpRequest request) { return target(request, "bindings"); }
    static String target(PluginHttpRequest request, String parent) {
        String[] segments = request.path().split("/");
        for (int i = 0; i + 1 < segments.length; i++) if (segments[i].equals(parent)) return java.net.URLDecoder.decode(segments[i + 1], java.nio.charset.StandardCharsets.UTF_8);
        throw new IllegalArgumentException("请求地址不完整");
    }
    static PluginHttpResponse guard(Supplier<Object> call) {
        try { return PluginHttpResponse.ok(call.get()); }
        catch (BiliFailure e) {
            Map<String,Object> body = Map.of("code", e.status(), "message", e.getMessage(), "reason", e.kind(), "retryAfterSeconds", e.retry());
            return new PluginHttpResponse(e.status(), e.retry() > 0 ? Map.of("Retry-After", String.valueOf(e.retry())) : Map.of(), "application/json", body, false);
        } catch (IllegalArgumentException | IllegalStateException e) { return PluginHttpResponse.rawJson(400, Map.of("code", 400, "message", e.getMessage())); }
    }
}
