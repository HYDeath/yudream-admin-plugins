package online.yudream.base.plugin.geetest.application;

import com.sun.net.httpserver.HttpServer;
import online.yudream.base.plugin.geetest.domain.GeetestSettings;
import online.yudream.base.plugin.geetest.domain.GeetestTicket;
import online.yudream.base.plugin.geetest.interfaces.controller.GeetestAdminController;
import online.yudream.base.plugin.geetest.interfaces.controller.GeetestCaptchaController;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.auth.RegisterAttempt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端点全流程：在线成功、离线挑战、极验不可达降级、白名单、风控封禁，
 * 以及「密钥/完整票据不出现在任何响应、审计文档与日志」。
 */
class GeetestCaptchaControllerTest {

    private static final String KEY = "dummy-captcha-key-for-tests-only";
    private static final String USERNAME = "alice";
    private static final String EMAIL = "alice@example.com";

    private HttpServer server;
    private String endpoint;
    private MemoryDocumentStore documents;
    private TestSupport.MemorySecretStore secrets;
    private GeetestSettingsService settingsService;
    private GeetestTicketService tickets;
    private GeetestChallengeService challenges;
    private GeetestRiskService risk;
    private GeetestAuditService audit;
    private GeetestCaptchaController controller;
    private GeetestRegisterGuard guard;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/validate";
        documents = new MemoryDocumentStore();
        secrets = new TestSupport.MemorySecretStore();
        documents.save(GeetestSettingsService.COLLECTION, GeetestSettingsService.DOCUMENT_ID,
                documentOf(TestSupport.online(endpoint)));
        secrets.put(GeetestSettingsService.SECRET_KEY, KEY.getBytes(StandardCharsets.UTF_8));

        settingsService = new GeetestSettingsService(documents, secrets);
        tickets = new GeetestTicketService(documents);
        challenges = new GeetestChallengeService(documents);
        risk = new GeetestRiskService(documents);
        audit = new GeetestAuditService(documents);
        controller = new GeetestCaptchaController(settingsService, new GeetestValidateClient(),
                tickets, challenges, risk, audit);
        guard = new GeetestRegisterGuard(settingsService, tickets, risk);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void onlineSuccessIssuesTicketThatGuardConsumesOnce() {
        server.createContext("/validate", exchange -> respond(exchange, 200, "{\"result\":\"success\"}"));
        server.start();

        PluginHttpResponse response = controller.verify(request(onlinePayload()));
        assertEquals(200, response.status());
        assertTrue(guard.onBeforeRegister(attempt()).allowed(), "拿到票据后注册应放行");
        assertFalse(guard.onBeforeRegister(attempt()).allowed(), "票据只能消费一次");
    }

    @Test
    void onlineFailIsRejectedAndAudited() {
        server.createContext("/validate", exchange ->
                respond(exchange, 200, "{\"result\":\"fail\",\"reason\":\"expired\"}"));
        server.start();

        PluginHttpResponse response = controller.verify(request(onlinePayload()));

        assertEquals(400, response.status());
        Map<String, Object> body = body(response);
        assertEquals("captcha_failed", body.get("error"));
        assertFalse(guard.onBeforeRegister(attempt()).allowed());
        assertEquals(1, auditDocuments().size());
        assertEquals("failure", auditDocuments().get(0).get("outcome"));
    }

    @Test
    void unreachableGeetestDegradesAndDoesNotBlockRegistration() {
        server.createContext("/validate", exchange -> respond(exchange, 503, "down"));
        server.start();

        PluginHttpResponse response = controller.verify(request(onlinePayload()));

        assertEquals(200, response.status());
        assertTrue(guard.onBeforeRegister(attempt()).allowed(), "降级放行后注册不得被阻塞");
        List<Map<String, Object>> audits = auditDocuments();
        assertEquals(1, audits.size());
        assertEquals("degraded", audits.get(0).get("outcome"));
    }

    @Test
    void timeoutDegradesInsteadOfHanging() {
        server.createContext("/validate", exchange -> {
            try {
                Thread.sleep(1_500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, "{\"result\":\"success\"}");
        });
        server.start();

        long started = System.currentTimeMillis();
        PluginHttpResponse response = controller.verify(request(onlinePayload()));
        long elapsed = System.currentTimeMillis() - started;

        assertEquals(200, response.status());
        assertTrue(elapsed < 4_000, "超时后应快速降级返回，实际 " + elapsed + "ms");
        assertTrue(guard.onBeforeRegister(attempt()).allowed());
    }

    @Test
    void offlineModeChallengeFlowWorks() {
        // 切到纯离线：无 captchaId / 无私钥
        documents.save(GeetestSettingsService.COLLECTION, GeetestSettingsService.DOCUMENT_ID,
                documentOf(TestSupport.offline()));

        PluginHttpResponse challengeResponse = controller.challenge(request(Map.of(
                "username", USERNAME, "email", EMAIL)));
        assertEquals(200, challengeResponse.status());
        Map<String, Object> challenge = body(challengeResponse);
        String challengeId = String.valueOf(challenge.get("challengeId"));
        String prefix = String.valueOf(challenge.get("prefix"));
        int difficulty = ((Number) challenge.get("difficulty")).intValue();
        String nonce = findNonce(prefix, difficulty);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", USERNAME);
        payload.put("email", EMAIL);
        payload.put("challengeId", challengeId);
        payload.put("nonce", nonce);

        assertEquals(200, controller.verify(request(payload)).status());
        assertTrue(guard.onBeforeRegister(attempt()).allowed());
        assertFalse(guard.onBeforeRegister(attempt()).allowed(), "离线票据同样只能消费一次");
    }

    @Test
    void offlineChallengeReplayIsRejected() {
        documents.save(GeetestSettingsService.COLLECTION, GeetestSettingsService.DOCUMENT_ID,
                documentOf(TestSupport.offline()));

        Map<String, Object> challenge = body(controller.challenge(request(Map.of(
                "username", USERNAME, "email", EMAIL))));
        String challengeId = String.valueOf(challenge.get("challengeId"));
        String prefix = String.valueOf(challenge.get("prefix"));
        int difficulty = ((Number) challenge.get("difficulty")).intValue();
        String nonce = findNonce(prefix, difficulty);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", USERNAME);
        payload.put("email", EMAIL);
        payload.put("challengeId", challengeId);
        payload.put("nonce", nonce);

        assertEquals(200, controller.verify(request(payload)).status());
        assertEquals(400, controller.verify(request(payload)).status(), "同一挑战不可复用");
    }

    @Test
    void whitelistedIpSkipsCaptcha() {
        documents.save(GeetestSettingsService.COLLECTION, GeetestSettingsService.DOCUMENT_ID,
                documentOf(new GeetestSettings(true, TestSupport.CAPTCHA_ID, true, false, true, 5, 30,
                        Set.of("10.1.2.3"), Set.of(), 800, 0, endpoint, 300, 30)));

        PluginHttpResponse response = controller.verify(requestWithIp(onlinePayload(), "10.1.2.3"));

        assertEquals(200, response.status());
        assertTrue(guard.onBeforeRegister(attempt()).allowed());
    }

    @Test
    void repeatedFailuresTriggerBan() {
        server.createContext("/validate", exchange -> respond(exchange, 200, "{\"result\":\"fail\"}"));
        server.start();

        for (int i = 0; i < 5; i++) {
            controller.verify(requestWithIp(onlinePayload(), "9.9.9.9"));
        }
        PluginHttpResponse banned = controller.verify(requestWithIp(onlinePayload(), "9.9.9.9"));

        assertEquals(429, banned.status());
        assertEquals("banned", body(banned).get("error"));
    }

    @Test
    void disabledPluginAcceptsNothingAndRequiresNothing() {
        documents.save(GeetestSettingsService.COLLECTION, GeetestSettingsService.DOCUMENT_ID,
                documentOf(TestSupport.disabled()));

        Map<String, Object> config = body(controller.config(request(Map.of())));
        assertEquals(false, config.get("required"));
        assertEquals("disabled", config.get("mode"));
        assertTrue(guard.onBeforeRegister(attempt()).allowed());

        PluginHttpResponse response = controller.verify(request(onlinePayload()));
        assertEquals(400, response.status());
        assertEquals("captcha_disabled", body(response).get("error"));
    }

    @Test
    void adminViewNeverExposesCaptchaKey() {
        GeetestAdminController admin = new GeetestAdminController(settingsService, audit, documents);
        Map<String, Object> view = body(admin.settings(request(Map.of())));

        assertTrue((Boolean) view.get("captchaKeyConfigured"));
        assertFalse(view.containsKey("captchaKey"));
        assertFalse(String.valueOf(view).contains(KEY));
    }

    @Test
    void adminSaveStoresKeyInSecretStoreOnly() {
        GeetestAdminController admin = new GeetestAdminController(settingsService, audit, documents);
        String newKey = "rotated-" + KEY;
        Map<String, Object> payload = new LinkedHashMap<>(documentOf(TestSupport.online(endpoint)));
        payload.put("captchaKey", newKey);

        Map<String, Object> view = body(admin.saveSettings(request(payload)));

        assertFalse(String.valueOf(view).contains(newKey));
        // 配置文档里不得出现密钥明文
        Map<String, Object> stored = documents.findById(GeetestSettingsService.COLLECTION,
                GeetestSettingsService.DOCUMENT_ID).orElseThrow();
        assertFalse(String.valueOf(stored).contains(newKey));
        assertEquals(newKey, new String(secrets.get(GeetestSettingsService.SECRET_KEY).orElseThrow(),
                StandardCharsets.UTF_8));
    }

    @Test
    void secretNeverAppearsInAuditOrConsoleDuringFullFlow() {
        server.createContext("/validate", exchange -> respond(exchange, 200, "{\"result\":\"success\"}"));
        server.start();

        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream capture = new PrintStream(captured, true, StandardCharsets.UTF_8);
        System.setOut(capture);
        System.setErr(capture);
        try {
            controller.config(request(Map.of()));
            controller.verify(request(onlinePayload()));
            controller.verify(requestWithIp(onlinePayload(), "8.8.8.8"));
            guard.onBeforeRegister(attempt());
            new GeetestAdminController(settingsService, audit, documents).settings(request(Map.of()));
            new GeetestAdminController(settingsService, audit, documents).audit(request(Map.of()));
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }

        String console = captured.toString(StandardCharsets.UTF_8);
        assertFalse(console.contains(KEY), "密钥不得出现在日志");

        List<Map<String, Object>> audits = auditDocuments();
        assertFalse(audits.isEmpty());
        for (Map<String, Object> record : audits) {
            String text = String.valueOf(record);
            assertFalse(text.contains(KEY), "密钥不得写入审计");
            // 审计只允许票据摘要，不允许完整主体键/凭证
            String digest = String.valueOf(record.get("ticketDigest"));
            assertTrue(digest.isEmpty() || digest.length() <= 12, "审计只允许票据摘要前缀");
        }
    }

    // ---- helpers ----

    private static String findNonce(String prefix, int difficulty) {
        for (int i = 0; i < 5_000_000; i++) {
            String candidate = Integer.toString(i);
            if (GeetestChallengeService.proofValid(prefix, candidate, difficulty)) {
                return candidate;
            }
        }
        throw new IllegalStateException("未找到满足难度的 nonce");
    }

    private Map<String, Object> onlinePayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("username", USERNAME);
        payload.put("email", EMAIL);
        payload.put("lot_number", "4dc3cfc2cdff448cad8d13107198d473");
        payload.put("captcha_output", "output");
        payload.put("pass_token", "token");
        payload.put("gen_time", "1700000000");
        return payload;
    }

    private RegisterAttempt attempt() {
        return new RegisterAttempt(USERNAME, USERNAME, EMAIL, Map.of());
    }

    private List<Map<String, Object>> auditDocuments() {
        return documents.findAll(GeetestAuditService.COLLECTION, 1, 100);
    }

    private static PluginHttpRequest request(Map<String, Object> payload) {
        return requestWithIp(payload, "127.0.0.1");
    }

    private static PluginHttpRequest requestWithIp(Map<String, Object> payload, String ip) {
        String body;
        try {
            body = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return new PluginHttpRequest("POST", "/", Map.of("x-forwarded-for", List.of(ip)),
                Map.of(), body, null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(PluginHttpResponse response) {
        return (Map<String, Object>) response.body();
    }

    /** 把设置写成文档形状，避免测试依赖内部转换方法的可见性。 */
    private static Map<String, Object> documentOf(GeetestSettings settings) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("enabled", settings.enabled());
        doc.put("captchaId", settings.captchaId());
        doc.put("offlineEnabled", settings.offlineEnabled());
        doc.put("riskControlEnabled", settings.riskControlEnabled());
        doc.put("maxFailures", settings.maxFailures());
        doc.put("banMinutes", settings.banMinutes());
        doc.put("whitelistIps", new java.util.ArrayList<>(settings.whitelistIps()));
        doc.put("whitelistUuids", new java.util.ArrayList<>(settings.whitelistUuids()));
        doc.put("validateTimeoutMs", settings.validateTimeoutMs());
        doc.put("validateRetry", settings.validateRetry());
        doc.put("validateEndpoint", settings.validateEndpoint());
        doc.put("ticketTtlSeconds", settings.ticketTtlSeconds());
        doc.put("failureWindowMinutes", settings.failureWindowMinutes());
        return doc;
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body) {
        try {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        } catch (Exception ignored) {
            // 客户端超时断开时服务端写出会失败，测试不关心
        }
    }
}
