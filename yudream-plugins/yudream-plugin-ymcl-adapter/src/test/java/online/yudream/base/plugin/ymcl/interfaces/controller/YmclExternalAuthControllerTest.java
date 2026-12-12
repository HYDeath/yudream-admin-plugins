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

    private PluginHttpRequest request(String path, Map<String, List<String>> query) {
        return new PluginHttpRequest("GET", "/v1/auth/external/" + path, Map.of(), query, null, null);
    }

    private String begin() {
        var body = (Map<?, ?>) controller.begin(request("qq-oauth/begin", Map.of())).body();
        return (String) body.get("flow_id");
    }

    private PluginHttpRequest callback(String state) {
        return request("landing", Map.of("state", List.of(state), "code", List.of("test")));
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
}
