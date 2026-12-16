package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class YmclGameSessionServiceTest {

    private static final String A = "13956099ba865b48ade16329cb083bc3";
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final Map<String, Map<String, Object>> store = new HashMap<>();
    private final PluginDocumentStore documents = new PluginDocumentStore() {
        public Map<String, Object> save(String c, String id, Map<String, Object> doc) { store.put(c + "/" + id, doc); return doc; }
        public Optional<Map<String, Object>> findById(String c, String id) { return Optional.ofNullable(store.get(c + "/" + id)); }
        public List<Map<String, Object>> findAll(String c, int p, int s) { return List.of(); }
        public List<Map<String, Object>> findByField(String c, String f, Object v, int p, int s) { return List.of(); }
        public long count(String c) { return store.size(); }
        public void delete(String c, String id) { store.remove(c + "/" + id); }
    };
    private final YmclGameSessionService service = new YmclGameSessionService(documents, now::get);

    @Test
    void activeOnlyWhileHeartbeatsArrive() {
        assertFalse(service.active(A));
        String id = service.register(7L, "13956099-ba86-5b48-ade1-6329cb083bc3");
        assertTrue(service.active(A));
        now.addAndGet(170_000);
        assertTrue(service.heartbeat(7L, id));
        now.addAndGet(170_000);
        assertTrue(service.active(A), "heartbeat extended the session");
        now.addAndGet(10_000);
        assertFalse(service.active(A), "no heartbeat within 180s");
        assertFalse(service.heartbeat(7L, id), "expired session must re-register");
    }

    @Test
    void endIsImmediateAndOwnerScoped() {
        String id = service.register(7L, A);
        service.end(8L, id);
        assertTrue(service.active(A), "another user cannot end it");
        assertFalse(service.heartbeat(8L, id), "another user cannot extend it");
        service.end(7L, id);
        assertFalse(service.active(A));
    }

    @Test
    void sessionsArePerProfile() {
        service.register(7L, A);
        assertFalse(service.active("ffffffffffffffffffffffffffffffff"));
        assertThrows(IllegalArgumentException.class, () -> service.register(7L, "not-a-uuid"));
    }

    @Test
    void perUserCapDropsOldest() {
        for (int i = 0; i < YmclGameSessionService.MAX_PER_USER + 3; i++) {
            service.register(7L, A);
            now.addAndGet(1);
        }
        assertEquals(YmclGameSessionService.MAX_PER_USER, service.size());
    }

    @Test
    void bridgeTokenStoredAsDigest() {
        assertFalse(service.bridgeTokenValid("anything"), "no token configured");
        String token = service.rotateBridgeToken();
        assertTrue(service.bridgeTokenValid(token));
        assertFalse(service.bridgeTokenValid(token + "x"));
        assertFalse(store.values().iterator().next().containsValue(token), "plain token never stored");
        String next = service.rotateBridgeToken();
        assertFalse(service.bridgeTokenValid(token), "rotation revokes the old token");
        assertTrue(service.bridgeTokenValid(next));
    }
}
