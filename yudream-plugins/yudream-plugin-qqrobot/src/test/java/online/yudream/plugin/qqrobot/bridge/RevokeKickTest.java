package online.yudream.plugin.qqrobot.bridge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.registrationreview.api.RegistrationRevokeListener;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.ws.PluginWsSession;
import online.yudream.plugin.qqrobot.application.service.BindCodeService;
import online.yudream.plugin.qqrobot.application.service.BindingService;
import online.yudream.plugin.qqrobot.application.service.RevokeKickListener;
import online.yudream.plugin.qqrobot.application.service.SettingsService;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** BUG-017：撤销审核后经桥接踢出在线主号与小号。合成数据，不连真实服务端。 */
class RevokeKickTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, Map<String, Object>> docs = new LinkedHashMap<>();
    private final PluginDocumentStore store = (PluginDocumentStore) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginDocumentStore.class}, (p, m, a) -> switch (m.getName()) {
                case "save" -> { docs.put(a[0] + "/" + a[1], (Map<String, Object>) a[2]); yield a[2]; }
                case "findById" -> Optional.ofNullable(docs.get(a[0] + "/" + a[1]));
                case "findAll", "findByField" -> List.of();
                case "count" -> 0L;
                default -> null;
            });
    private final SettingsService settings = new SettingsService(store);
    private final BridgeHub hub = new BridgeHub(settings, new BindCodeService(), new BindingService(store, settings),
            null, null, null, null);
    private final Map<String, List<JsonNode>> frames = new LinkedHashMap<>();

    private void server(String id, String name, List<String> online, boolean open) throws Exception {
        List<JsonNode> sent = new ArrayList<>();
        frames.put(id, sent);
        PluginWsSession socket = (PluginWsSession) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PluginWsSession.class}, (p, m, a) -> switch (m.getName()) {
                    case "id" -> "ws-" + id;
                    case "isOpen" -> open;
                    case "sendText" -> { sent.add(mapper.readTree((String) a[0])); yield null; }
                    default -> null;
                });
        hub.open(socket, id, name);
        if (online != null) {
            hub.onText("ws-" + id, mapper.writeValueAsString(Map.of("type", "state.report",
                    "data", Map.of("onlinePlayers", online))));
        }
        sent.clear();
    }

    private List<JsonNode> sent(String id, String type) {
        return frames.get(id).stream().filter(frame -> type.equals(frame.path("type").asText())).toList();
    }

    @Test void closingOneServerPreservesQueriesOnOtherServers() throws Exception {
        server("sim-a", "A", List.of("Alex"), true);
        server("sim-b", "B", List.of(), true);
        var request = hub.requestContainer("Alex", "", "inventory", 0, "sim-a").orElseThrow();
        hub.close("ws-sim-b");
        assertFalse(request.future().isDone());
        hub.close("ws-sim-a");
        assertTrue(request.future().isCompletedExceptionally());
    }

    @Test void kickOnlineTargetsOnlyServersReportingThePlayerAndUsesConsoleKick() throws Exception {
        server("sim-a", "A", List.of("S1Mac71e9", "Other"), true);
        server("sim-b", "B", List.of("Other"), true);
        server("legacy", "Legacy", null, true);
        var results = hub.kickOnline("s1mac71e9", "你的注册审核已被撤销，请联系管理员");
        assertEquals(1, results.size());
        assertEquals("s1mac71e9@A", results.getFirst().target());
        assertTrue(results.getFirst().sent());
        var run = sent("sim-a", "command.run");
        assertEquals(1, run.size());
        assertEquals("kick s1mac71e9 你的注册审核已被撤销，请联系管理员", run.getFirst().path("data").path("command").asText());
        assertEquals(1, sent("sim-a", "bind.reboot").size());
        assertTrue(frames.get("sim-b").isEmpty());
        assertTrue(frames.get("legacy").isEmpty());
    }

    @Test void closedSessionIsReportedAsFailureAndUnsafeNamesAreNeverSent() throws Exception {
        server("sim-a", "A", List.of("S1Alt3901", "bad;op"), false);
        var results = hub.kickOnline("S1Alt3901", "x");
        assertEquals(1, results.size());
        assertFalse(results.getFirst().sent());
        assertTrue(hub.kickOnline("bad;op", "x").isEmpty());
        assertTrue(hub.kickOnline("a b", "x").isEmpty());
    }

    @Test void legacyAdminKickNowAlsoRunsConsoleKick() throws Exception {
        server("sim-a", "A", List.of(), true);
        assertTrue(hub.kick("sim-a", "Steve", "bye"));
        assertEquals("kick Steve bye", sent("sim-a", "command.run").getFirst().path("data").path("command").asText());
        assertFalse(hub.kick("missing", "Steve", "bye"));
    }

    @Test void listenerKicksMainAndAltsAcrossServers() throws Exception {
        server("sim-a", "A", List.of("S1Main"), true);
        server("sim-b", "B", List.of("S1Alt"), true);
        var listener = new RevokeKickListener(owner -> {
            assertEquals(384254690034065408L, owner);
            return List.of("S1Main", "S1Alt", "s1main", "S1Offline");
        }, hub::kickOnline);
        var outcome = listener.onRevoked(new RegistrationRevokeListener.Revocation("app", "384254690034065408", "",
                RegistrationRevokeListener.DEFAULT_KICK_MESSAGE));
        assertEquals(List.of("S1Main@A", "S1Alt@B"), outcome.kicked());
        assertTrue(outcome.failed().isEmpty());
        assertEquals("kick S1Alt 你的注册审核已被撤销，请联系管理员",
                sent("sim-b", "command.run").getFirst().path("data").path("command").asText());
        assertEquals(1, sent("sim-a", "command.run").size());
    }

    @Test void listenerNeverThrows() {
        var failing = new RevokeKickListener(owner -> { throw new IllegalStateException("skin down"); }, hub::kickOnline);
        var outcome = assertDoesNotThrow(() -> failing.onRevoked(
                new RegistrationRevokeListener.Revocation("app", "42", "", "")));
        assertFalse(outcome.failed().isEmpty());
        var badKicker = new RevokeKickListener(owner -> List.of("S1Main"), (name, msg) -> { throw new RuntimeException("io"); });
        assertEquals(List.of("S1Main：RuntimeException"),
                badKicker.onRevoked(new RegistrationRevokeListener.Revocation("app", "42", "", "")).failed());
        assertEquals(List.of("无效的用户 ID"),
                badKicker.onRevoked(new RegistrationRevokeListener.Revocation("app", "abc", "", "")).failed());
        var offline = new RevokeKickListener(owner -> List.of("S1Main"), hub::kickOnline)
                .onRevoked(new RegistrationRevokeListener.Revocation("app", "42", "", ""));
        assertTrue(offline.kicked().isEmpty());
        assertTrue(offline.detail().contains("角色当前不在线"));
    }
}
