package online.yudream.plugin.aichatbot.infrastructure.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/** 插件外部媒体适配；不读取宿主供应商凭据。远程图片和每一跳重定向均校验公网地址。 */
public class AiChatbotRemoteClient implements AutoCloseable {
    public static final int MAX_LOG_BYTES = 2 * 1024 * 1024;
    public static final int MAX_IMAGE_BYTES = 8 * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public byte[] image(String url) {
        URI uri = publicUri(url);
        for (int hop = 0; hop < 4; hop++) {
            HttpResponse<InputStream> response = send(HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(20)).header("User-Agent", "YuDream-AiChatbot/1.7 (+https://yudream.online)").GET().build());
            try (InputStream input = response.body()) {
                if (response.statusCode() >= 300 && response.statusCode() < 400) {
                    uri = publicUri(uri.resolve(response.headers().firstValue("location").orElseThrow(
                            () -> new IllegalArgumentException("图片重定向缺少地址"))).toString());
                    continue;
                }
                requireSuccess(response.statusCode());
                return bounded(input, MAX_IMAGE_BYTES);
            } catch (java.io.IOException error) { throw new IllegalArgumentException("读取远程图片失败", error); }
        }
        throw new IllegalArgumentException("图片重定向次数过多");
    }

    public JsonNode getJson(String url) {
        var request = HttpRequest.newBuilder(publicUri(url)).timeout(Duration.ofSeconds(15))
                .header("User-Agent", "YuDream-AiChatbot/1.7 (+https://yudream.online)").header("Accept", "application/json").GET().build();
        return json(send(request));
    }

    /** 日志只下载当前附件的公网地址；限制实际响应体，读取超时后取消传输。 */
    public byte[] logFile(String url) {
        URI uri = publicUri(url);
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
        for (int redirects = 0; redirects <= 3; redirects++) {
            var bytes = new java.io.ByteArrayOutputStream();
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
                    .header("User-Agent", "YuDream-AiChatbot/LogAnalysis")
                    .header("Accept", "text/plain, application/octet-stream").GET().build();
            var pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArrayConsumer(chunk -> chunk.ifPresent(part -> {
                if ((long) bytes.size() + part.length > MAX_LOG_BYTES) throw new IllegalArgumentException("日志超过 2 MiB");
                bytes.writeBytes(part);
            })));
            try {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new java.util.concurrent.TimeoutException();
                var response = pending.get(remaining, java.util.concurrent.TimeUnit.NANOSECONDS);
                if (response.statusCode() >= 300 && response.statusCode() < 400) {
                    uri = publicUri(uri.resolve(response.headers().firstValue("location")
                            .orElseThrow(() -> new IllegalArgumentException("日志重定向缺少地址"))).toString());
                    continue;
                }
                requireSuccess(response.statusCode());
                if (bytes.size() == 0) throw new IllegalArgumentException("日志为空");
                return bytes.toByteArray();
            } catch (InterruptedException error) {
                pending.cancel(true); Thread.currentThread().interrupt(); throw new IllegalStateException("日志读取已取消");
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) {
                pending.cancel(true); throw new IllegalArgumentException("日志下载失败或超时");
            }
        }
        throw new IllegalArgumentException("日志重定向次数过多");
    }

    public JsonNode postJson(String endpoint, String apiKey, Map<String, Object> body) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(configuredUri(endpoint)).timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)));
            if (apiKey != null && !apiKey.isBlank()) request.header("Authorization", "Bearer " + apiKey);
            return json(send(request.build()));
        } catch (java.io.IOException error) { throw new IllegalArgumentException("视觉请求编码失败", error); }
    }

    private JsonNode json(HttpResponse<InputStream> response) {
        try (InputStream input = response.body()) {
            requireSuccess(response.statusCode());
            return JSON.readTree(bounded(input, 2 * 1024 * 1024));
        } catch (java.io.IOException error) { throw new IllegalArgumentException("外部服务返回的 JSON 无效", error); }
    }

    private HttpResponse<InputStream> send(HttpRequest request) {
        try { return client.send(request, HttpResponse.BodyHandlers.ofInputStream()); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException("媒体请求已中断", error); }
        catch (java.io.IOException error) { throw new IllegalArgumentException("媒体服务暂时无法连接", error); }
    }

    public static byte[] bounded(InputStream input, int max) throws java.io.IOException {
        byte[] bytes = input.readNBytes(max + 1);
        if (bytes.length == 0 || bytes.length > max) throw new IllegalArgumentException("媒体为空或超过大小限制");
        return bytes;
    }

    public static URI publicUri(String value) {
        URI uri = basicUri(value);
        try {
            for (InetAddress address : InetAddress.getAllByName(uri.getHost())) {
                byte[] bytes = address.getAddress();
                int first = bytes[0] & 255, second = bytes[1] & 255;
                if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                        || address.isSiteLocalAddress() || address.isMulticastAddress()
                        || (bytes.length == 4 && (first == 0 || first >= 224 || first == 100 && second >= 64 && second <= 127
                        || first == 198 && (second == 18 || second == 19)))
                        || (bytes.length == 16 && (first & 0xfe) == 0xfc))
                    throw new IllegalArgumentException("媒体地址必须为公网 HTTP(S) 地址");
            }
        } catch (java.net.UnknownHostException error) { throw new IllegalArgumentException("无法解析媒体域名", error); }
        return uri;
    }

    /** 管理员可连接本机模型；凭据只允许经 HTTPS 或环回 HTTP 发送，且不跟随重定向。 */
    public static URI configuredUri(String value) {
        URI uri = basicUri(value);
        if (!"https".equalsIgnoreCase(uri.getScheme()) && !"localhost".equalsIgnoreCase(uri.getHost())
                && !"127.0.0.1".equals(uri.getHost()) && !"[::1]".equals(uri.getHost()))
            throw new IllegalArgumentException("视觉服务必须使用 HTTPS；本机服务可用环回 HTTP");
        return uri;
    }

    private static URI basicUri(String value) {
        try {
            URI uri = URI.create(value);
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null)
                throw new IllegalArgumentException("媒体地址必须为 HTTP(S)，且不能包含凭据或片段");
            return uri;
        } catch (NullPointerException error) { throw new IllegalArgumentException("媒体地址不能为空"); }
    }

    private void requireSuccess(int status) {
        if (status < 200 || status >= 300) throw new IllegalArgumentException("媒体服务返回 HTTP " + status);
    }

    @Override public void close() { client.shutdownNow(); }
}
