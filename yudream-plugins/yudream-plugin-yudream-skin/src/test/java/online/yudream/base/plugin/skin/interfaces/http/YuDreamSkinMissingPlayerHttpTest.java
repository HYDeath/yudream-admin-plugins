package online.yudream.base.plugin.skin.interfaces.http;

import online.yudream.base.plugin.skin.application.service.SkinPlayerNotFoundException;
import online.yudream.base.plugin.skin.application.service.YuDreamSkinAppService;
import online.yudream.base.plugin.skin.domain.aggregate.SkinPlayer;
import online.yudream.base.plugin.skin.infrastructure.repository.YuDreamSkinRepository;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 不存在的角色返回 404；别人的角色仍按冲突拒绝（409），不当作不存在。 */
class YuDreamSkinMissingPlayerHttpTest {

    private static final long OWNER = 1001L;
    private YuDreamSkinAppService service;
    private YuDreamSkinHttpFacade facade;

    @BeforeEach
    void setUp() {
        var repository = new YuDreamSkinRepository(new InMemoryDocuments(), null);
        service = new YuDreamSkinAppService(repository, null);
        repository.savePlayer(new SkinPlayer("bob-uuid", "2002", "Bob", "bob", null, null, null, 1L,
                SkinPlayer.KIND_OFFLINE, null));
        facade = new YuDreamSkinHttpFacade(service, null);
    }

    @Test
    void serviceSignalsMissingPlayerDistinctly() {
        assertThrows(SkinPlayerNotFoundException.class, () -> service.gameLoginState("Ghost", String.valueOf(OWNER)));
        var foreign = assertThrows(IllegalArgumentException.class, () -> service.gameLoginState("Bob", String.valueOf(OWNER)));
        assertEquals(IllegalArgumentException.class, foreign.getClass());
    }

    @Test
    void gameLoginOnMissingPlayerIs404() {
        PluginHttpResponse response = facade.myGameLogin(request("GET", "/me/players/Ghost/game-login", ""));
        assertEquals(404, response.status());
        assertEquals("角色不存在：Ghost", ((Map<?, ?>) response.body()).get("message"));
        PluginHttpResponse update = facade.updateMyGameLogin(request("PUT", "/me/players/Ghost/game-login", "{\"enabled\":true}"));
        assertEquals(404, update.status());
    }

    @Test
    void gameLoginOnForeignPlayerStaysConflict() {
        assertEquals(409, facade.myGameLogin(request("GET", "/me/players/Bob/game-login", "")).status());
    }

    @Test
    void renameDeleteAndTexturesOnMissingPlayerAre404() {
        assertEquals(404, facade.renameMyPlayer(request("PUT", "/me/players/Ghost/name", "{\"name\":\"Ghost2\"}")).status());
        assertEquals(404, facade.deleteMyPlayer(request("DELETE", "/me/players/Ghost", "")).status());
        assertEquals(404, facade.assignMyTextures(request("PUT", "/me/players/Ghost/textures", "{}")).status());
    }

    private static PluginHttpRequest request(String method, String path, String body) {
        return new PluginHttpRequest(method, path, Map.of(), Map.of(), body, new PluginPrincipal(OWNER, List.of()));
    }

    /** 与 YuDreamSkinAppServiceAssignmentTest 相同的内存文档库。 */
    private static final class InMemoryDocuments implements PluginDocumentStore {

        private final Map<String, Map<String, Map<String, Object>>> collections = new LinkedHashMap<>();

        @Override
        public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
            Map<String, Object> saved = new LinkedHashMap<>(document);
            saved.put("id", id);
            collections.computeIfAbsent(collection, ignored -> new LinkedHashMap<>()).put(id, saved);
            return new LinkedHashMap<>(saved);
        }

        @Override
        public Optional<Map<String, Object>> findById(String collection, String id) {
            return Optional.ofNullable(collections.getOrDefault(collection, Map.of()).get(id))
                    .map(LinkedHashMap::new);
        }

        @Override
        public List<Map<String, Object>> findAll(String collection, int page, int size) {
            return collections.getOrDefault(collection, Map.of()).values().stream()
                    .skip((long) (page - 1) * size).limit(size).map(LinkedHashMap::new)
                    .map(document -> (Map<String, Object>) document).toList();
        }

        @Override
        public List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) {
            return collections.getOrDefault(collection, Map.of()).values().stream()
                    .filter(document -> Objects.equals(document.get(field), value))
                    .skip((long) (page - 1) * size).limit(size).map(LinkedHashMap::new)
                    .map(document -> (Map<String, Object>) document).toList();
        }

        @Override
        public long count(String collection) {
            return collections.getOrDefault(collection, Map.of()).size();
        }

        @Override
        public void delete(String collection, String id) {
            Map<String, Map<String, Object>> records = collections.get(collection);
            if (records != null) {
                records.remove(id);
            }
        }
    }
}
