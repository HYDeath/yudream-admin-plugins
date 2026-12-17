package online.yudream.base.plugin.skin.infrastructure.mineskin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

/**
 * MineSkin v2 客户端：把 PNG 交给 MineSkin 用 Mojang 账号上传，换回 Mojang 签名的 textures（value + signature），
 * 纹理地址在 textures.minecraft.net，原版客户端可见。
 *
 * <p>无 API Key 也可用（免费档，约 10 次/分、60 次/时）；有 Key 时带 {@code Authorization: Bearer}。
 * 限流以响应里的 {@code rateLimit.next.absolute} / {@code x-ratelimit-nextrequest} 为准，由调用方等待。
 */
public class MineSkinClient {

    public static final String BASE = "https://api.mineskin.org";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String USER_AGENT = "YaoguangSkin/1.0";

    public enum State { COMPLETED, PENDING, RATE_LIMITED, FAILED }

    /** nextRequestAt：MineSkin 允许的下一次请求时间（毫秒时间戳，0 = 未给出）。 */
    public record Outcome(State state, String jobId, String value, String signature, String skinUrl,
                          String mineskinUuid, long nextRequestAt, String error) {
        static Outcome failed(String error, long next) {
            return new Outcome(State.FAILED, null, null, null, null, null, next, error);
        }
    }

    private final HttpClient http;
    private final String base;

    public MineSkinClient() {
        this(BASE);
    }

    public MineSkinClient(String base) {
        this.base = base;
        // JDK 默认 java.net.preferIPv6Addresses=false：双栈域名先连 IPv4
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** 提交生成任务（POST /v2/queue，multipart）。 */
    public Outcome submit(byte[] png, String variant, String name, String apiKey) throws Exception {
        String boundary = "----ygskin" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream body = new ByteArrayOutputStream(png.length + 512);
        field(body, boundary, "variant", variant);
        field(body, boundary, "visibility", "unlisted");
        if (name != null && !name.isBlank()) {
            field(body, boundary, "name", name.length() > 40 ? name.substring(0, 40) : name);
        }
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"skin.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(png);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + "/v2/queue"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()));
        return send(request, apiKey);
    }

    /** 查询任务（GET /v2/queue/{jobId}）。 */
    public Outcome poll(String jobId, String apiKey) throws Exception {
        if (jobId == null || !jobId.matches("[A-Za-z0-9_-]{1,64}")) {
            return Outcome.failed("invalid_job", 0);
        }
        return send(HttpRequest.newBuilder(URI.create(base + "/v2/queue/" + jobId))
                .timeout(Duration.ofSeconds(20)).GET(), apiKey);
    }

    private Outcome send(HttpRequest.Builder request, String apiKey) throws Exception {
        request.header("User-Agent", USER_AGENT).header("Accept", "application/json");
        if (apiKey != null && !apiKey.isBlank()) {
            request.header("Authorization", "Bearer " + apiKey.trim());
        }
        HttpResponse<byte[]> response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        long headerNext = response.headers().firstValue("x-ratelimit-nextrequest")
                .map(MineSkinClient::parseLong).orElse(0L);
        return parse(response.statusCode(), response.body(), headerNext, System.currentTimeMillis());
    }

    static Outcome parse(int status, byte[] raw, long headerNext, long now) {
        JsonNode root;
        try {
            root = MAPPER.readTree(raw == null || raw.length == 0 ? "{}".getBytes(StandardCharsets.UTF_8) : raw);
        } catch (Exception malformed) {
            return Outcome.failed("HTTP " + status + " 非 JSON 响应", now + 10_000);
        }
        long next = headerNext;
        JsonNode nextNode = root.path("rateLimit").path("next");
        if (nextNode.path("absolute").canConvertToLong() && nextNode.path("absolute").asLong() > 0) {
            next = Math.max(next, nextNode.path("absolute").asLong());
        } else if (nextNode.path("relative").canConvertToLong()) {
            next = Math.max(next, now + nextNode.path("relative").asLong());
        }
        if (status == 429) {
            return new Outcome(State.RATE_LIMITED, null, null, null, null, null, Math.max(next, now + 6_000),
                    firstError(root, "rate_limited"));
        }
        JsonNode job = root.path("job");
        String jobId = text(job, "id");
        JsonNode skin = root.path("skin");
        JsonNode data = skin.path("texture").path("data");
        String value = text(data, "value");
        String signature = text(data, "signature");
        if (status / 100 == 2 && value != null && signature != null) {
            return new Outcome(State.COMPLETED, jobId, value, signature, text(skin.path("texture").path("url"), "skin"),
                    text(skin, "uuid"), next, null);
        }
        String jobStatus = text(job, "status");
        if (status / 100 == 2 && jobId != null
                && ("waiting".equals(jobStatus) || "active".equals(jobStatus) || "unknown".equals(jobStatus)
                || "completed".equals(jobStatus))) {
            return new Outcome(State.PENDING, jobId, null, null, null, null, next, null);
        }
        return Outcome.failed("HTTP " + status + " " + firstError(root, jobStatus == null ? "failed" : jobStatus),
                Math.max(next, now + 5_000));
    }

    private static String firstError(JsonNode root, String fallback) {
        JsonNode errors = root.path("errors");
        if (errors.isArray() && !errors.isEmpty()) {
            String code = text(errors.get(0), "code");
            if (code != null) {
                return code;
            }
        }
        return fallback;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
    }

    private static long parseLong(String raw) {
        try {
            return Long.parseLong(raw.trim());
        } catch (RuntimeException ignored) {
            return 0L;
        }
    }

    private static void field(ByteArrayOutputStream body, String boundary, String name, String value) {
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n").getBytes(StandardCharsets.UTF_8));
    }
}
