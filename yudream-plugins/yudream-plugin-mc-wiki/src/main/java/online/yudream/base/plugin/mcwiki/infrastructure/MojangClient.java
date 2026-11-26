package online.yudream.base.plugin.mcwiki.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import online.yudream.base.plugin.mcwiki.api.McWikiApi.McVersionInfo;

public final class MojangClient {
    private static final URI MANIFEST = URI.create("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
    /** 小文件（版本清单、版本详情、资源索引）的默认超时；大文件必须用 {@link #download(String, Duration)} 指定更长的超时。 */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    private final HttpClient http;
    private final ObjectMapper mapper;
    public MojangClient(HttpClient http, ObjectMapper mapper) { this.http = Objects.requireNonNull(http); this.mapper = Objects.requireNonNull(mapper); }
    public List<McVersionInfo> manifest() {
        try {
            HttpRequest request = HttpRequest.newBuilder(MANIFEST).timeout(DEFAULT_TIMEOUT).GET().build();
            JsonNode root = mapper.readTree(http.send(request, HttpResponse.BodyHandlers.ofByteArray()).body());
            List<McVersionInfo> result = new ArrayList<>();
            String latest = root.path("latest").path("release").asText("");
            for (JsonNode node : root.path("versions")) result.add(new McVersionInfo(node.path("id").asText(), node.path("type").asText(), node.path("releaseTime").asText(null), node.path("url").asText(null), latest.equals(node.path("id").asText())));
            return List.copyOf(result);
        } catch (IOException ex) {
            throw new IllegalStateException("无法获取 Mojang 版本清单，来源 " + MANIFEST, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("获取 Mojang 版本清单被中断，来源 " + MANIFEST, ex);
        }
    }
    /** 按默认 30 秒超时下载小文件。 */
    public byte[] download(String url) { return download(url, DEFAULT_TIMEOUT); }

    /**
     * 指定超时下载。默认 30 秒只适合小文件：mc-assets 渲染资产包约 17.9MB，
     * 慢链路上 30 秒必然超时，调用方按文件规模自选（资产包用 {@code RenderAssetStore.ASSET_TIMEOUT}）。
     * 非 2xx 响应直接抛 {@link DownloadException} 并带上 HTTP 状态，避免把错误页正文当成资源内容；
     * 异常信息始终包含 URL，便于在任务日志里定位失败的下载。
     */
    public byte[] download(String url, Duration timeout) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Objects.requireNonNull(timeout)).GET().build();
        try {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            int status = response.statusCode();
            if (status < 200 || status >= 300) throw new DownloadException(url, status, "服务器返回非成功状态");
            return response.body();
        } catch (IOException ex) {
            // 只有真正被中断时才恢复中断标记：网络异常直接置位会让后续重试的退避等待立刻抛中断
            throw new DownloadException(url, -1, ex.getClass().getSimpleName() + (ex.getMessage() == null ? "" : "：" + ex.getMessage()), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new DownloadException(url, -1, "下载被中断", ex);
        }
    }
    public JsonNode versionDetails(String url) {
        try {
            return mapper.readTree(http.send(HttpRequest.newBuilder(URI.create(url)).timeout(DEFAULT_TIMEOUT).GET().build(), HttpResponse.BodyHandlers.ofByteArray()).body());
        } catch (IOException ex) {
            throw new IllegalStateException("无法获取 Minecraft 版本详情，来源 " + url, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("获取 Minecraft 版本详情被中断，来源 " + url, ex);
        }
    }

    /** 下载失败：携带 URL、HTTP 状态与原因，供任务日志和重试诊断直接使用。 */
    public static final class DownloadException extends RuntimeException {
        private final String url;
        private final int status;
        public DownloadException(String url, int status, String reason) { this(url, status, reason, null); }
        public DownloadException(String url, int status, String reason, Throwable cause) { super(reason, cause); this.url = url; this.status = status; }
        public String url() { return url; }
        /** HTTP 状态码；-1 表示没有拿到响应（连接失败、读超时、中断等）。 */
        public int status() { return status; }
        /** 诊断描述：状态码 + URL + 原因。 */
        public String describe() {
            String reason = getMessage() == null ? "" : getMessage();
            return (status > 0 ? "HTTP " + status + " · " : "无 HTTP 响应 · ") + url + (reason.isBlank() ? "" : " · " + reason);
        }
    }
}
