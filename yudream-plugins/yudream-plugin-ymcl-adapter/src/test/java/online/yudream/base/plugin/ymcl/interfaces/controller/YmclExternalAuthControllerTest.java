package online.yudream.base.plugin.ymcl.interfaces.controller;

import com.sun.net.httpserver.HttpServer;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class YmclExternalAuthControllerTest {
    private final YmclPdsTestSupport.Documents documents = new YmclPdsTestSupport.Documents();
    private final AtomicInteger exchanges = new AtomicInteger();
    private volatile String lastExchangeQuery;
    private HttpServer host;
    private YmclExternalAuthController controller;
    private String outcome = "{\"outcome\":\"LOGIN\",\"session\":{\"token\":\"fixture\"}}";

    @BeforeEach
    void setUp() throws IOException {
        host = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        host.createContext("/api/external-login/qq-oauth/", exchange -> {
            String result = switch (exchange.getRequestURI().getPath()) {
                case "/api/external-login/qq-oauth/status" -> "true";
                case "/api/external-login/qq-oauth/oauth2/authorize" ->
                        "{\"state\":\"launcher\",\"authorizationUrl\":\"https://graph.qq.com/\"}";
                case "/api/external-login/qq-oauth/oauth2/callback" -> {
                    exchanges.incrementAndGet();
                    lastExchangeQuery = exchange.getRequestURI().getRawQuery();
                    yield outcome;
                }
                default -> "null";
            };
            byte[] body = ("{\"data\":" + result + "}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        host.start();
        documents.save("ymcl_config", "domain", Map.of("qq_only", true));
        controller = new YmclExternalAuthController(documents, new YmclCapabilitiesController(
                "ymcl-adapter", "test", documents, () -> "测试站",
                () -> "http://127.0.0.1:" + host.getAddress().getPort(), () -> false, () -> false, () -> false));
    }

    @AfterEach
    void stop() { host.stop(0); }

    private static final String LAUNCHER_IP = "203.0.113.5";
    private static final String OTHER_IP = "198.51.100.7";

    private PluginHttpRequest request(String path, Map<String, List<String>> query) {
        return request(path, query, LAUNCHER_IP);
    }

    private PluginHttpRequest request(String path, Map<String, List<String>> query, String ip) {
        Map<String, List<String>> headers = ip == null ? Map.of() : Map.of("X-Real-IP", List.of(ip));
        return new PluginHttpRequest("GET", "/v1/auth/external/" + path, headers, query, null, null);
    }

    private Map<?, ?> beginBody() {
        return (Map<?, ?>) controller.begin(request("qq-oauth/begin", Map.of())).body();
    }

    private String begin() {
        return (String) beginBody().get("flow_id");
    }

    private PluginHttpRequest callback(String state) {
        return callback(state, LAUNCHER_IP);
    }

    private PluginHttpRequest callback(String state, String ip) {
        return request("landing", Map.of("state", List.of(state), "code", List.of("test")), ip);
    }

    private String confirmToken(String body) {
        var matcher = java.util.regex.Pattern.compile("name=\"t\" value=\"([0-9a-f]{32})\"").matcher(body);
        assertTrue(matcher.find(), body);
        return matcher.group(1);
    }

    private PluginHttpRequest confirm(String token, String code, String ip) {
        return request("confirm", Map.of("t", List.of(token), "code", List.of(code)), ip);
    }

    private Map<?, ?> poll(String id) {
        return (Map<?, ?>) controller.poll(request("qq-oauth/poll", Map.of("flowId", List.of(id)))).body();
    }

    @Test
    void acceptsOnlyQqOauth2() {
        var response = controller.providers(request("providers", Map.of()));
        assertEquals(Map.of("providers", List.of(Map.of("code", "qq-oauth", "name", "QQ",
                "types", List.of("oauth2")))), response.body());
        assertEquals(400, controller.begin(request("other/begin", Map.of())).status());
        assertEquals(400, controller.begin(request("qq-oauth/begin", Map.of("type", List.of("other")))).status());
    }

    @Test
    void consumesLauncherCallbackAndResultOnceWithoutConsumingWebLogin() {
        String id = begin();
        assertEquals("pending", poll(id).get("status"));
        assertEquals(Map.of("owned", true), controller.flowOwner(callback("launcher")).body());
        assertEquals(410, controller.landing(callback("website")).status());
        assertEquals(0, exchanges.get());
        assertEquals(200, controller.landing(callback("launcher")).status());
        assertEquals(Map.of("owned", false), controller.flowOwner(callback("launcher")).body());
        assertEquals(410, controller.landing(callback("launcher")).status());
        assertEquals(1, exchanges.get());
        assertEquals("fixture", poll(id).get("access_token"));
        assertEquals("expired", poll(id).get("status"));
        assertEquals(0, documents.count("ymcl_external_flows"));
    }

    @Test
    void unboundPlayerGoesToOfficialSiteWithoutBindingSecretInUrl() {
        outcome = "{\"outcome\":\"BIND_REQUIRED\",\"bindingToken\":\"fixture\"}";
        String id = begin();
        var response = controller.landing(callback("launcher"));
        assertEquals("/login.html", response.headers().get("Location"));
        assertEquals("bind_required", poll(id).get("status"));
    }

    @Test
    void malformedSessionIsTerminal() {
        outcome = "{\"outcome\":\"LOGIN\",\"session\":{}}";
        String id = begin();
        assertEquals(502, controller.landing(callback("launcher")).status());
        assertEquals("error", poll(id).get("status"));
    }

    @Test
    void abandonedFlowExpiresWithItsIndex() {
        String id = begin();
        var flow = documents.findById("ymcl_external_flows", id).orElseThrow();
        flow.put("createdAt", "1000");
        documents.save("ymcl_external_flows", id, flow);
        controller.clearExpiredFlows();
        assertEquals(0, documents.count("ymcl_external_flows"));
        assertEquals(Map.of("owned", false), controller.flowOwner(callback("launcher")).body());
    }

    // ---- 登录安全审计发现 13：确认码默认关闭，只在域身份开启时生效 ----

    private void requireCode() {
        documents.save("ymcl_config", "domain", Map.of("qq_only", true,
                YmclExternalAuthController.CODE_REQUIRED_KEY, true));
    }

    @Test
    void beginOmitsConfirmationCodeByDefault() {
        assertFalse(beginBody().containsKey("user_code"));
    }

    @Test
    void landingFromAnotherNetworkCompletesDirectlyByDefault() {
        String id = begin();
        assertEquals(200, controller.landing(callback("launcher", OTHER_IP)).status());
        assertEquals(1, exchanges.get());
        assertEquals("fixture", poll(id).get("access_token"));
    }

    @Test
    void landingWithoutClientAddressCompletesDirectlyByDefault() {
        String id = (String) ((Map<?, ?>) controller.begin(request("qq-oauth/begin", Map.of(), null)).body()).get("flow_id");
        assertEquals(200, controller.landing(callback("launcher", null)).status());
        assertEquals(1, exchanges.get());
        assertEquals("fixture", poll(id).get("access_token"));
    }

    @Test
    void enabledCodeBlocksForwardedLinkEvenOnTheSameNetwork() {
        requireCode();
        var begun = beginBody();
        assertTrue(String.valueOf(begun.get("user_code")).matches("[A-HJ-NP-Z2-9]{6}"), String.valueOf(begun));
        String id = (String) begun.get("flow_id");
        var landing = controller.landing(callback("launcher"));
        assertEquals(200, landing.status());
        String token = confirmToken((String) landing.body());
        assertEquals(0, exchanges.get(), "QQ code must not be exchanged before confirmation");
        var pending = poll(id);
        assertEquals("pending", pending.get("status"));
        assertEquals(true, pending.get("confirmation_required"));
        assertNull(pending.get("access_token"));
        assertEquals(410, controller.landing(callback("launcher")).status());
        for (int i = 1; i < YmclExternalAuthController.MAX_CONFIRM_ATTEMPTS; i++) {
            assertEquals(400, controller.confirm(confirm(token, "AAAAAA", OTHER_IP)).status());
        }
        assertEquals(403, controller.confirm(confirm(token, "AAAAAA", OTHER_IP)).status());
        assertEquals(0, exchanges.get());
        assertEquals("error", poll(id).get("status"));
        assertEquals(410, controller.confirm(confirm(token, "AAAAAA", OTHER_IP)).status());
    }

    @Test
    void enabledCodeCompletesOnceWhenOwnerTypesIt() {
        requireCode();
        var begun = beginBody();
        String id = (String) begun.get("flow_id");
        String code = (String) begun.get("user_code");
        String token = confirmToken((String) controller.landing(callback("launcher", OTHER_IP)).body());
        assertEquals(400, controller.confirm(confirm(token, "ZZZZZZ", OTHER_IP)).status());
        String typed = code.substring(0, 3).toLowerCase() + "-" + code.substring(3);
        assertEquals(200, controller.confirm(confirm(token, typed, OTHER_IP)).status());
        assertEquals(1, exchanges.get());
        assertEquals("fixture", poll(id).get("access_token"));
        assertEquals(410, controller.confirm(confirm(token, code, OTHER_IP)).status());
        assertEquals(1, exchanges.get());
        assertEquals(0, documents.count("ymcl_external_flows"));
    }

    @Test
    void flowStartedBeforeCodeWasEnabledStillCompletes() {
        String id = begin();
        requireCode();
        assertEquals(200, controller.landing(callback("launcher", OTHER_IP)).status());
        assertEquals("fixture", poll(id).get("access_token"));
    }

    @Test
    void capabilitiesAdvertiseConfirmationOnlyWhenEnabled() {
        var caps = new YmclCapabilitiesController("ymcl-adapter", "test", documents, () -> "测试站",
                () -> "http://127.0.0.1", () -> false, () -> false, () -> false);
        assertFalse(externalMethod(caps).containsKey("confirmation"));
        requireCode();
        assertEquals("user_code", externalMethod(caps).get("confirmation"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> externalMethod(YmclCapabilitiesController caps) {
        var body = caps.buildCapabilities("http://127.0.0.1");
        var auth = (Map<String, Object>) body.get("auth");
        for (Object method : (List<?>) auth.get("methods")) {
            var map = (Map<String, Object>) method;
            if ("external".equals(map.get("type"))) return map;
        }
        throw new AssertionError("no external method: " + body);
    }

    @Test
    void hostExchangeMarksTheSessionAsLauncher() {
        begin();
        assertEquals(200, controller.landing(callback("launcher")).status());
        assertNotNull(lastExchangeQuery);
        assertTrue(java.util.Arrays.asList(lastExchangeQuery.split("&")).contains("client=launcher"), lastExchangeQuery);
    }

    @Test
    void passwordLoginEndpointAsksForALauncherSession() {
        assertEquals("http://127.0.0.1/api/user/login?client=launcher",
                YmclCapabilitiesController.passwordMethod("http://127.0.0.1").get("endpoint"));
    }
}
