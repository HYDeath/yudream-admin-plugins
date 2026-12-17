package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class YmclOfficialResolveControllerTest {

    static final String UUID = "069a79f444e94726a5befca90e38aaf5";
    final List<String> lookedUp = new ArrayList<>();
    final AtomicLong now = new AtomicLong(1_000_000L);

    YmclOfficialResolveController controller(Optional<YmclOfficialResolveController.LinkedAccount> account) {
        return new YmclOfficialResolveController(token -> switch (token) {
            case "good" -> new YmclOfficialResolveController.OfficialProfile(UUID, "Notch");
            case "expired" -> throw new YmclOfficialResolveController.InvalidTokenException("401");
            case "noprofile" -> throw new YmclOfficialResolveController.NoProfileException("404");
            default -> throw new YmclOfficialResolveController.UpstreamException("timeout");
        }, uuid -> {
            lookedUp.add(uuid);
            return account;
        }, now::get);
    }

    static PluginHttpRequest post(String body, String ip) {
        return new PluginHttpRequest("POST", "/v1/auth/official/resolve",
                ip == null ? Map.of() : Map.of("X-Real-IP", List.of(ip)), Map.of(), body, Map.of(), null);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> body(PluginHttpResponse response) {
        return (Map<String, Object>) response.body();
    }

    @Test
    void linkedReturnsRoleAndOfficialNameOnly() {
        var response = controller(Optional.of(new YmclOfficialResolveController.LinkedAccount("YgPlayer", false)))
                .resolve(post("{\"access_token\":\"good\"}", "1.1.1.1"));
        assertEquals(200, response.status());
        assertEquals(Map.of("linked", true, "roleName", "YgPlayer", "officialName", "Notch"), body(response));
        assertEquals(List.of(UUID), lookedUp, "lookup uses the UUID Mojang returned");
    }

    @Test
    void lockedAccountStillLinkedWithFlag() {
        var response = controller(Optional.of(new YmclOfficialResolveController.LinkedAccount("YgPlayer", true)))
                .resolve(post("{\"access_token\":\"good\"}", "1.1.1.1"));
        assertEquals(Map.of("linked", true, "roleName", "YgPlayer", "locked", true, "officialName", "Notch"), body(response));
    }

    @Test
    void unlinkedReturnsOfficialName() {
        var response = controller(Optional.empty()).resolve(post("{\"access_token\":\"good\"}", "1.1.1.1"));
        assertEquals(200, response.status());
        assertEquals(Map.of("linked", false, "officialName", "Notch"), body(response));
    }

    @Test
    void clientSuppliedUuidIsIgnored() {
        var response = controller(Optional.empty()).resolve(post(
                "{\"access_token\":\"good\",\"uuid\":\"ffffffffffffffffffffffffffffffff\",\"id\":\"x\"}", "1.1.1.1"));
        assertEquals(200, response.status());
        assertEquals(List.of(UUID), lookedUp);
    }

    @Test
    void errorsMapToContract() {
        var c = controller(Optional.empty());
        assertEquals(401, c.resolve(post("{\"access_token\":\"expired\"}", "1.1.1.2")).status());
        assertEquals(Map.of("error", "invalid_token"), body(c.resolve(post("{\"access_token\":\"expired\"}", "1.1.1.3"))));
        assertEquals(Map.of("error", "upstream"), body(c.resolve(post("{\"access_token\":\"slow\"}", "1.1.1.4"))));
        assertEquals(502, c.resolve(post("{\"access_token\":\"slow\"}", "1.1.1.5")).status());
        assertEquals(404, c.resolve(post("{\"access_token\":\"noprofile\"}", "1.1.1.6")).status());
        for (String bad : new String[]{null, "", "{}", "not json", "[]", "{\"access_token\":\"\"}",
                "{\"access_token\":123}", "{\"access_token\":\"a b\"}", "{\"access_token\":\"a\\r\\nX: y\"}",
                "{\"accessToken\":\"good\"}"}) {
            var response = c.resolve(post(bad, "2.2.2." + (bad == null ? 0 : bad.length())));
            assertEquals(400, response.status(), String.valueOf(bad));
            assertEquals(Map.of("error", "invalid_request"), body(response));
        }
        assertTrue(lookedUp.isEmpty());
    }

    @Test
    void unavailableLookupIs503() {
        var c = new YmclOfficialResolveController(token -> new YmclOfficialResolveController.OfficialProfile(UUID, "Notch"),
                uuid -> { throw new YmclOfficialResolveController.LookupUnavailableException("down"); }, now::get);
        var response = c.resolve(post("{\"access_token\":\"good\"}", "1.1.1.1"));
        assertEquals(503, response.status());
        assertEquals(Map.of("error", "unavailable"), body(response));
    }

    @Test
    void rateLimitTenPerMinutePerAddress() {
        var c = controller(Optional.empty());
        for (int i = 0; i < 10; i++) assertEquals(400, c.resolve(post("{}", "3.3.3.3")).status());
        var limited = c.resolve(post("{\"access_token\":\"good\"}", "3.3.3.3"));
        assertEquals(429, limited.status());
        assertEquals("rate_limited", body(limited).get("error"));
        assertEquals(60, body(limited).get("retry_after"));
        assertEquals(200, c.resolve(post("{\"access_token\":\"good\"}", "3.3.3.4")).status(), "other address unaffected");
        now.addAndGet(60_000);
        assertEquals(200, c.resolve(post("{\"access_token\":\"good\"}", "3.3.3.3")).status(), "window resets");
    }

    @Test
    void rateLimitKeyCannotBeSpoofedViaForwardedFor() {
        assertEquals("9.9.9.9", YmclOfficialResolveController.clientAddress(new PluginHttpRequest("POST", "/", Map.of(
                "X-Forwarded-For", List.of("1.2.3.4, 9.9.9.9")), Map.of(), "", Map.of(), null)));
        assertEquals("5.5.5.5", YmclOfficialResolveController.clientAddress(new PluginHttpRequest("POST", "/", Map.of(
                "X-Forwarded-For", List.of("1.2.3.4"), "x-real-ip", List.of("5.5.5.5")), Map.of(), "", Map.of(), null)));
    }

    @Test
    void describeNeverEmpty() {
        assertEquals("UpstreamException: x <- SocketTimeoutException",
                YmclOfficialResolveController.describe(new YmclOfficialResolveController.UpstreamException("x",
                        new java.net.SocketTimeoutException())));
    }

    // --- Mojang client: response parsing and IPv4-only resolution ---

    static byte[] http(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void parsesContentLengthAndChunkedBodies() throws Exception {
        var plain = YmclMojangProfileClient.parse(http("HTTP/1.1 200 OK\r\nContent-Length: 34\r\n\r\n{\"id\":\"" + UUID.substring(0, 25) + "\"}xx"));
        assertEquals(200, plain.status());
        assertEquals(34, plain.body().length);
        var chunked = YmclMojangProfileClient.parse(http("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n"
                + "5\r\n{\"id\"\r\n" + "2;ext=1\r\n:1\r\n" + "1\r\n}\r\n0\r\n\r\n"));
        assertEquals("{\"id\":1}", new String(chunked.body(), StandardCharsets.UTF_8));
    }

    @Test
    void interpretsMojangStatuses() throws Exception {
        String ok = "{\"id\":\"" + UUID + "\",\"name\":\"Notch\",\"skins\":[]}";
        var profile = YmclMojangProfileClient.interpret(new YmclMojangProfileClient.Response(200, ok.getBytes()));
        assertEquals(new YmclOfficialResolveController.OfficialProfile(UUID, "Notch"), profile);
        assertThrows(YmclOfficialResolveController.InvalidTokenException.class,
                () -> YmclMojangProfileClient.interpret(new YmclMojangProfileClient.Response(401, new byte[0])));
        assertThrows(YmclOfficialResolveController.InvalidTokenException.class,
                () -> YmclMojangProfileClient.interpret(new YmclMojangProfileClient.Response(403, new byte[0])));
        assertThrows(YmclOfficialResolveController.NoProfileException.class,
                () -> YmclMojangProfileClient.interpret(new YmclMojangProfileClient.Response(404, new byte[0])));
        assertThrows(YmclOfficialResolveController.UpstreamException.class,
                () -> YmclMojangProfileClient.interpret(new YmclMojangProfileClient.Response(429, new byte[0])));
        assertThrows(YmclOfficialResolveController.UpstreamException.class,
                () -> YmclMojangProfileClient.interpret(new YmclMojangProfileClient.Response(200, "{\"id\":\"zz\",\"name\":\"a\"}".getBytes())));
    }

    @Test
    void ipv6OnlyResolutionIsUpstreamErrorWithoutConnecting() throws Exception {
        var client = new YmclMojangProfileClient(host -> new java.net.InetAddress[]{java.net.InetAddress.getByName("::1")});
        var error = assertThrows(YmclOfficialResolveController.UpstreamException.class, () -> client.fetch("t"));
        assertTrue(error.getMessage().contains("IPv4"));
    }
}
