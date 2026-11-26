package online.yudream.base.plugin.geetest.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.geetest.domain.GeetestSettings;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 极验 4.0 二次校验客户端。
 *
 * <p>官方接口：{@code POST/GET application/x-www-form-urlencoded} 到
 * {@code https://gcaptcha4.geetest.com/validate?captcha_id=...}，业务参数
 * lot_number / captcha_output / pass_token / gen_time / sign_token 走表单体。
 * captcha_id 放 query 是官方建议（异常时便于在日志里按 id 定位）。</p>
 *
 * <p>超时与重试策略：单次请求超时 {@code validateTimeoutMs}；仅对「网络类失败」
 * （IO 异常、超时、5xx）重试 {@code validateRetry} 次，绝不重试「极验明确判定失败」，
 * 否则等于给攻击者多重试错机会。全部耗尽仍不可达时返回 {@link GeetestVerdict#UNAVAILABLE}，
 * 由上层按官方建议走降级判定，不阻塞注册。</p>
 *
 * <p>密钥安全：{@code captchaKey} 只用于本地计算 sign_token，绝不出现在请求日志里；
 * 重试退避不打印 payload。</p>
 */
public class GeetestValidateClient {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

    private final HttpClient http;

    public GeetestValidateClient() {
        this(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
    }

    public GeetestValidateClient(HttpClient http) {
        this.http = http;
    }

    /**
     * 请求极验二次校验。
     *
     * @param settings   配置快照（提供 endpoint、captchaId、超时与重试）
     * @param captchaKey 私钥，仅本地参与签名
     * @param payload    前端回传的四个字段：lot_number / captcha_output / pass_token / gen_time
     * @return 判定结果；不可达时 {@link GeetestVerdict#UNAVAILABLE}
     */
    public ValidationOutcome validate(GeetestSettings settings, String captchaKey, Map<String, String> payload) {
        String lotNumber = value(payload, "lot_number");
        String signToken;
        try {
            signToken = GeetestSigner.signToken(captchaKey, lotNumber);
        } catch (RuntimeException e) {
            return new ValidationOutcome(GeetestVerdict.FAIL, "私钥未配置", 0);
        }

        Map<String, String> form = new LinkedHashMap<>();
        form.put("lot_number", lotNumber);
        form.put("captcha_output", value(payload, "captcha_output"));
        form.put("pass_token", value(payload, "pass_token"));
        form.put("gen_time", value(payload, "gen_time"));
        form.put("sign_token", signToken);

        String url = settings.validateEndpoint()
                + (settings.validateEndpoint().contains("?") ? "&" : "?")
                + "captcha_id=" + encode(settings.captchaId());
        String body = encodeForm(form);

        int attempts = Math.max(1, settings.validateRetry() + 1);
        long started = System.nanoTime();
        String lastReason = "";
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofMillis(settings.validateTimeoutMs()))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .header("Accept", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build();
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() != 200) {
                    lastReason = "http_" + response.statusCode();
                    continue;
                }
                ValidationOutcome parsed = parse(response.body(), elapsedMs(started));
                if (parsed.verdict() != GeetestVerdict.UNAVAILABLE) {
                    return parsed;
                }
                lastReason = parsed.reason();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new ValidationOutcome(GeetestVerdict.UNAVAILABLE, "interrupted", elapsedMs(started));
            } catch (Exception e) {
                // 不打印 e.getMessage() 之外的任何内容；该消息不含密钥（由 HTTP 客户端生成）
                lastReason = e.getClass().getSimpleName();
            }
        }
        return new ValidationOutcome(GeetestVerdict.UNAVAILABLE,
                lastReason.isBlank() ? "unavailable" : lastReason, elapsedMs(started));
    }

    /**
     * 解析极验响应。官方三种形态：
     * 成功 {@code {"result":"success","reason":"","captcha_args":{...}}}；
     * 失败 {@code {"result":"fail","reason":"pass_token expire",...}}；
     * 请求异常 {@code {"status":"error","code":"-50005",...}}（此时无 result 字段）。
     */
    ValidationOutcome parse(String responseBody, long elapsedMs) {
        if (responseBody == null || responseBody.isBlank()) {
            return new ValidationOutcome(GeetestVerdict.UNAVAILABLE, "empty_body", elapsedMs);
        }
        try {
            Map<?, ?> node = JSON.readValue(responseBody, Map.class);
            Object result = node.get("result");
            if (result == null) {
                Object code = node.get("code");
                Object msg = node.get("msg");
                return new ValidationOutcome(GeetestVerdict.UNAVAILABLE,
                        "error_" + (code == null ? "unknown" : String.valueOf(code)) + "_"
                                + (msg == null ? "" : String.valueOf(msg)), elapsedMs);
            }
            GeetestVerdict verdict = GeetestVerdict.of(true, String.valueOf(result));
            Object rawReason = node.get("reason");
            String reason = rawReason == null ? "" : String.valueOf(rawReason);
            return new ValidationOutcome(verdict, reason, elapsedMs);
        } catch (Exception e) {
            return new ValidationOutcome(GeetestVerdict.UNAVAILABLE, "invalid_json", elapsedMs);
        }
    }

    private static String value(Map<String, String> payload, String key) {
        if (payload == null) {
            return "";
        }
        String value = payload.get(key);
        return value == null ? "" : value;
    }

    private static String encodeForm(Map<String, String> form) {
        StringBuilder builder = new StringBuilder();
        form.forEach((key, value) -> {
            if (builder.length() > 0) {
                builder.append('&');
            }
            builder.append(encode(key)).append('=').append(encode(value));
        });
        return builder.toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }

    /** 二次校验结果与耗时（耗时用于审计与超时排查，不含任何敏感字段）。 */
    public record ValidationOutcome(GeetestVerdict verdict, String reason, long elapsedMs) {
    }
}
