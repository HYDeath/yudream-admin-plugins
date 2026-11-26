package online.yudream.base.plugin.geetest.application;

import com.sun.net.httpserver.HttpServer;
import online.yudream.base.plugin.geetest.domain.GeetestSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 二次校验客户端：响应解析、重试策略、超时降级。
 * 用本地 HttpServer 模拟极验，端口随机，不触外网。
 */
class GeetestValidateClientTest {

    /** 测试用假私钥：与真实极验后台无关，仅用于验证签名参与与不外泄。 */
    private static final String KEY = "fake-test-key-0d1e2f3a4b5c6d7e";

    private HttpServer server;
    private String endpoint;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/validate";
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void successResponseParsesAsPass() {
        server.createContext("/validate", exchange -> respond(exchange, 200, "{\"result\":\"success\",\"reason\":\"\"}"));
        server.start();

        GeetestValidateClient.ValidationOutcome outcome =
                new GeetestValidateClient().validate(settings(1_000, 0), KEY, payload());

        assertEquals(GeetestVerdict.PASS, outcome.verdict());
    }

    @Test
    void failResponseParsesAsFail() {
        server.createContext("/validate", exchange ->
                respond(exchange, 200, "{\"result\":\"fail\",\"reason\":\"pass_token expire\"}"));
        server.start();

        GeetestValidateClient.ValidationOutcome outcome =
                new GeetestValidateClient().validate(settings(1_000, 0), KEY, payload());

        assertEquals(GeetestVerdict.FAIL, outcome.verdict());
        assertEquals("pass_token expire", outcome.reason());
    }

    @Test
    void non200IsUnavailable() {
        server.createContext("/validate", exchange -> respond(exchange, 503, "upstream down"));
        server.start();

        GeetestValidateClient.ValidationOutcome outcome =
                new GeetestValidateClient().validate(settings(1_000, 0), KEY, payload());

        assertEquals(GeetestVerdict.UNAVAILABLE, outcome.verdict());
        assertTrue(outcome.reason().contains("503") || outcome.reason().contains("http"));
    }

    @Test
    void geetestErrorEnvelopeIsUnavailable() {
        server.createContext("/validate", exchange ->
                respond(exchange, 200, "{\"status\":\"error\",\"code\":\"-50005\",\"msg\":\"illegal gen_time\"}"));
        server.start();

        GeetestValidateClient.ValidationOutcome outcome =
                new GeetestValidateClient().validate(settings(1_000, 0), KEY, payload());

        assertEquals(GeetestVerdict.UNAVAILABLE, outcome.verdict());
        assertTrue(outcome.reason().contains("-50005"));
    }

    @Test
    void malformedJsonIsUnavailable() {
        server.createContext("/validate", exchange -> respond(exchange, 200, "not json at all"));
        server.start();

        assertEquals(GeetestVerdict.UNAVAILABLE,
                new GeetestValidateClient().validate(settings(1_000, 0), KEY, payload()).verdict());
    }

    @Test
    void timeoutDegradesToUnavailableWithoutBlocking() {
        server.createContext("/validate", exchange -> {
            try {
                Thread.sleep(800);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, "{\"result\":\"success\"}");
        });
        server.start();

        long started = System.currentTimeMillis();
        GeetestValidateClient.ValidationOutcome outcome =
                new GeetestValidateClient().validate(settings(200, 0), KEY, payload());
        long elapsed = System.currentTimeMillis() - started;

        assertEquals(GeetestVerdict.UNAVAILABLE, outcome.verdict());
        assertTrue(elapsed < 3_000, "超时必须快速返回，实际耗时 " + elapsed + "ms");
    }

    @Test
    void retriesOnlyOnTransportFailures() {
        AtomicInteger calls = new AtomicInteger();
        server.createContext("/validate", exchange -> {
            int count = calls.incrementAndGet();
            // 第一次 500，第二次成功 —— 重试应拿到成功结果
            respond(exchange, count == 1 ? 500 : 200, "{\"result\":\"success\"}");
        });
        server.start();

        GeetestValidateClient.ValidationOutcome outcome =
                new GeetestValidateClient().validate(settings(2_000, 1), KEY, payload());

        assertEquals(GeetestVerdict.PASS, outcome.verdict());
        assertEquals(2, calls.get());
    }

    @Test
    void definitiveFailIsNotRetried() {
        AtomicInteger calls = new AtomicInteger();
        server.createContext("/validate", exchange -> {
            calls.incrementAndGet();
            respond(exchange, 200, "{\"result\":\"fail\",\"reason\":\"expired\"}");
        });
        server.start();

        GeetestValidateClient.ValidationOutcome outcome =
                new GeetestValidateClient().validate(settings(2_000, 2), KEY, payload());

        assertEquals(GeetestVerdict.FAIL, outcome.verdict());
        assertEquals(1, calls.get(), "判定失败不可重试，否则等于给攻击者多次试错机会");
    }

    @Test
    void missingKeyFailsClosedWithoutCallingRemote() {
        AtomicInteger calls = new AtomicInteger();
        server.createContext("/validate", exchange -> {
            calls.incrementAndGet();
            respond(exchange, 200, "{\"result\":\"success\"}");
        });
        server.start();

        GeetestValidateClient.ValidationOutcome outcome =
                new GeetestValidateClient().validate(settings(1_000, 0), "  ", payload());

        assertEquals(GeetestVerdict.FAIL, outcome.verdict());
        assertEquals(0, calls.get());
    }

    @Test
    void captchaIdGoesInQueryAndSignatureIsSentButNeverLogged() {
        AtomicInteger calls = new AtomicInteger();
        StringBuilder received = new StringBuilder();
        server.createContext("/validate", exchange -> {
            calls.incrementAndGet();
            received.append(exchange.getRequestURI().getQuery()).append("|")
                    .append(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "{\"result\":\"success\"}");
        });
        server.start();

        new GeetestValidateClient().validate(settings(1_000, 0), KEY, payload());

        String captured = received.toString();
        assertTrue(captured.contains("captcha_id=captcha-id-123"), captured);
        assertTrue(captured.contains("sign_token="), captured);
        assertTrue(captured.contains("lot_number="), captured);
        // 私钥本身绝不作为参数外发
        assertFalse(captured.contains(KEY));
    }

    private static Map<String, String> payload() {
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("lot_number", "4dc3cfc2cdff448cad8d13107198d473");
        payload.put("captcha_output", "output");
        payload.put("pass_token", "token");
        payload.put("gen_time", "1700000000");
        return payload;
    }

    private GeetestSettings settings(int timeoutMs, int retry) {
        return new GeetestSettings(true, "captcha-id-123", true, false, true, 5, 30,
                Set.of(), Set.of(), timeoutMs, retry, endpoint, 300, 30);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
