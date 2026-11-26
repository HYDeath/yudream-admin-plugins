package online.yudream.base.plugin.epay.interfaces;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class EpayParameters {
    private EpayParameters() { }

    public static Map<String, String> read(PluginHttpRequest request) {
        Map<String, String> result = new LinkedHashMap<>();
        if (request.query() != null) {
            request.query().forEach((name, values) -> {
                if (values == null || values.size() != 1) throw new IllegalArgumentException("参数不能重复");
                put(result, name, values.getFirst());
            });
        }
        String body = request.body();
        if (body != null && !body.isBlank()) {
            if (body.length() > 16384) throw new IllegalArgumentException("请求体过大");
            String contentType = request.headers().entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase("content-type"))
                    .map(Map.Entry::getValue).flatMap(List::stream).findFirst().orElse("");
            if (!contentType.toLowerCase(java.util.Locale.ROOT).startsWith("application/x-www-form-urlencoded")) {
                throw new IllegalArgumentException("请使用 application/x-www-form-urlencoded");
            }
            for (String pair : body.split("&")) {
                if (pair.isEmpty()) continue;
                String[] pieces = pair.split("=", 2);
                put(result, decode(pieces[0]), pieces.length == 1 ? "" : decode(pieces[1]));
            }
        }
        if (result.size() > 64) throw new IllegalArgumentException("参数过多");
        return result;
    }

    private static void put(Map<String, String> result, String name, String value) {
        if (name == null || name.isEmpty() || name.length() > 64 || value == null || value.length() > 4096) {
            throw new IllegalArgumentException("参数格式无效");
        }
        if (result.putIfAbsent(name, value) != null) throw new IllegalArgumentException("参数不能重复");
    }
    private static String decode(String value) { return URLDecoder.decode(value, StandardCharsets.UTF_8); }
}
