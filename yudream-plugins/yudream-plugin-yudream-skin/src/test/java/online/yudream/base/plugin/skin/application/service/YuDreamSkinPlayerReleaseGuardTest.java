package online.yudream.base.plugin.skin.application.service;

import online.yudream.base.plugin.skin.api.PluginSkinPlayerReleaseGuard;
import online.yudream.base.plugin.skin.application.cmd.RenamePlayerCmd;
import online.yudream.base.plugin.skin.domain.aggregate.SkinPlayer;
import online.yudream.base.plugin.skin.infrastructure.repository.YuDreamSkinRepository;
import online.yudream.base.plugin.skin.interfaces.http.YuDreamSkinHttpFacade;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BUG-012：仍有游戏登录的角色不能被删除或改名释放角色名。 */
class YuDreamSkinPlayerReleaseGuardTest {

    private static final String OWNER = "1001";
    private static final String PLAYER = "AltRole";
    private static final String UUID = "0123456789abcdef0123456789abcdef";
    private static final String REASON = "该角色已开通游戏登录";

    private YuDreamSkinRepository repository;
    private YuDreamSkinAppService service;
    private final List<PluginSkinPlayerReleaseGuard> guards = new ArrayList<>();
    private final List<String> asked = new ArrayList<>();

    @BeforeEach
    void setUp() {
        repository = new YuDreamSkinRepository(new InMemoryDocuments(), null);
        service = new YuDreamSkinAppService(repository, null);
        service.bindPlayerReleaseGuards(() -> guards);
        repository.savePlayer(new SkinPlayer(UUID, OWNER, PLAYER, "altrole", null, null, null, 1L,
                SkinPlayer.KIND_OFFLINE, null));
    }

    private void blockWhileLoginExists() {
        guards.add(profile -> {
            asked.add(profile.uuid() + "/" + profile.name() + "/" + profile.ownerId());
            return Optional.of(REASON);
        });
    }

    @Test
    void ownDeleteIsRefusedWith409WhileGameLoginExists() {
        blockWhileLoginExists();
        var http = new YuDreamSkinHttpFacade(service, null);

        PluginHttpResponse response = http.deleteMyPlayer(request("DELETE", "/me/players/" + PLAYER));

        assertEquals(409, response.status());
        assertEquals(Map.of("code", "PLAYER_IN_USE", "message", REASON), response.body());
        assertTrue(repository.findPlayerByName(PLAYER).isPresent(), "role must survive a refused delete");
        assertEquals(List.of(UUID + "/" + PLAYER + "/" + OWNER), asked);
    }

    @Test
    void adminDeleteAndRenameAreRefusedToo() {
        blockWhileLoginExists();

        var deleteFailure = assertThrows(SkinPlayerReleaseBlockedException.class, () -> service.deletePlayer(PLAYER));
        assertEquals(409, deleteFailure.status());
        var renameFailure = assertThrows(SkinPlayerReleaseBlockedException.class,
                () -> service.renameOwnPlayer(PLAYER, OWNER, new RenamePlayerCmd("OtherName")));
        assertEquals(REASON, renameFailure.getMessage());

        assertEquals(PLAYER, repository.findPlayerByName(PLAYER).orElseThrow().name());
        assertFalse(repository.findPlayerByName("OtherName").isPresent());
    }

    @Test
    void renameToSameNameDoesNotReleaseTheName() {
        blockWhileLoginExists();

        assertEquals(PLAYER, service.renameOwnPlayer(PLAYER, OWNER, new RenamePlayerCmd(PLAYER)).name());
        assertTrue(asked.isEmpty());
    }

    @Test
    void deleteProceedsWhenNoGuardBlocks() {
        guards.add(profile -> Optional.empty());

        service.deleteOwnPlayer(PLAYER, OWNER);

        assertFalse(repository.findPlayerByName(PLAYER).isPresent());
    }

    @Test
    void deleteProceedsWithoutAnyGuard() {
        new YuDreamSkinAppService(repository, null).deleteOwnPlayer(PLAYER, OWNER);

        assertFalse(repository.findPlayerByName(PLAYER).isPresent());
    }

    @Test
    void failingGuardFailsClosedWith503() {
        guards.add(profile -> { throw new IllegalStateException("db down"); });
        var http = new YuDreamSkinHttpFacade(service, null);

        PluginHttpResponse response = http.deleteMyPlayer(request("DELETE", "/me/players/" + PLAYER));

        assertEquals(503, response.status());
        assertEquals("RELEASE_GUARD_UNAVAILABLE", ((Map<?, ?>) response.body()).get("code"));
        assertTrue(repository.findPlayerByName(PLAYER).isPresent());
    }

    private static PluginHttpRequest request(String method, String path) {
        return new PluginHttpRequest(method, path, Map.of(), Map.of(), "",
                new PluginPrincipal(Long.valueOf(OWNER), List.of()));
    }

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
