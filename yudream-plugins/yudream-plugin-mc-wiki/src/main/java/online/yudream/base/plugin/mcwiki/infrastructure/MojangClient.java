package online.yudream.base.plugin.mcwiki.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import online.yudream.base.plugin.mcwiki.api.McWikiApi.McVersionInfo;

public final class MojangClient {
    private static final URI MANIFEST = URI.create("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
    /** 普通 JSON / 小文件请求的默认超时。 */
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    private final HttpClient http;
    private final ObjectMapper mapper;
    public MojangClient(HttpClient http, ObjectMapper mapper) { this.http = Objects.requireNonNull(http); this.mapper = Objects.requireNonNull(mapper); }

    /** 非 2xx 响应：把 URL、状态码与响应片段带给上层，避免只剩一句“下载失败”。 */
    public static final class HttpStatusException extends IOException {
        private final String url;
        private final int status;
        public HttpStatusException(String url, int status, String snippet) {
            super("HTTP " + status + " " + url + (snippet == null || snippet.isBlank() ? "" : "：" + snippet));
            this.url = url;
            this.status = status;
        }
        public String url() { return url; }
        public int status() { return status; }
    }

    public List<McVersionInfo> manifest() {
        try {
            HttpRequest request = HttpRequest.newBuilder(MANIFEST).timeout(DEFAULT_TIMEOUT).GET().build();
            JsonNode root = mapper.readTree(http.send(request, HttpResponse.BodyHandlers.ofByteArray()).body());
            List<McVersionInfo> result = new ArrayList<>();
            String latest = root.path("latest").path("release").asText("");
            for (JsonNode node : root.path("versions")) result.add(new McVersionInfo(node.path("id").asText(), node.path("type").asText(), node.path("releaseTime").asText(null), node.path("url").asText(null), latest.equals(node.path("id").asText())));
            return List.copyOf(result);
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("无法获取 Mojang 版本清单", ex);
        }
    }

    public byte[] download(String url) { return download(url, DEFAULT_TIMEOUT); }

    /**
     * 按指定超时下载为字节数组，仅用于小文件（版本 JSON、资源索引）。
     * 大文件（十几 MB 的资产包）请用 {@link #downloadToFile(String, Path, Duration)}。
     */
    public byte[] download(String url, Duration timeout) {
        try {
            byte[] body = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(timeout).GET().build(), HttpResponse.BodyHandlers.ofByteArray()).body();
            return Objects.requireNonNull(body, "响应体为空");
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("无法下载 " + url + "（" + describe(ex) + "）", ex);
        }
    }

    /**
     * 流式下载到目标文件：响应体边读边写，不把整包驻留内存。
     * 只有 2xx 才落盘；失败时抛出带 URL 与 HTTP 状态的异常，便于任务日志定位。
     */
    public Path downloadToFile(String url, Path target, Duration timeout) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(timeout).GET().build();
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            try (InputStream in = response.body()) {
                if (status / 100 != 2) {
                    String snippet = new String(in.readNBytes(256), java.nio.charset.StandardCharsets.UTF_8);
                    throw new HttpStatusException(url, status, snippet);
                }
                if (target.getParent() != null) Files.createDirectories(target.getParent());
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return target;
        } catch (HttpStatusException ex) {
            try { Files.deleteIfExists(target); } catch (IOException ignored) { }
            throw new IllegalStateException("无法下载 " + url + "（" + ex.getMessage() + "）", ex);
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            // 半截文件不能留在临时目录里冒充成功产物
            try { Files.deleteIfExists(target); } catch (IOException ignored) { }
            throw new IllegalStateException("无法下载 " + url + "（" + describe(ex) + "）", ex);
        }
    }

    /** 异常摘要：保留类型名，避免 NullPointerException 之类只留下空消息。 */
    private static String describe(Exception ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getName() : ex.getClass().getSimpleName() + ": " + message;
    }

    public JsonNode versionDetails(String url) {
        try { return mapper.readTree(http.send(HttpRequest.newBuilder(URI.create(url)).timeout(DEFAULT_TIMEOUT).GET().build(), HttpResponse.BodyHandlers.ofByteArray()).body()); }
        catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("无法获取 Minecraft 版本详情", ex);
        }
    }
}
