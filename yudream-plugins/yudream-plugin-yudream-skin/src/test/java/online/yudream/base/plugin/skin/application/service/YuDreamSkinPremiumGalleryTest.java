package online.yudream.base.plugin.skin.application.service;

import online.yudream.base.plugin.skin.application.cmd.AssignTextureCmd;
import online.yudream.base.plugin.skin.domain.aggregate.SkinPlayer;
import online.yudream.base.plugin.skin.domain.aggregate.SkinTexture;
import online.yudream.base.plugin.skin.infrastructure.official.OfficialTextureImporter;
import online.yudream.base.plugin.skin.infrastructure.official.PremiumSkinResolver;
import online.yudream.base.plugin.skin.infrastructure.repository.YuDreamSkinRepository;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 1.7.6：正版皮肤（来源切换 / 按需同步）与公共皮肤库。 */
class YuDreamSkinPremiumGalleryTest {

    private static final String OWNER = "10";
    private static final String OTHER = "20";
    private static final String PREMIUM = "069a79f444e94726a5befca90e38aaf5";
    private static final String URL_A = "https://textures.minecraft.net/texture/aaa";
    private static final String URL_B = "https://textures.minecraft.net/texture/bbb";

    private YuDreamSkinRepository repository;
    private YuDreamSkinAppService service;
    private PremiumSkinResolver resolver;
    private final List<String> imports = new ArrayList<>();
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private PremiumSkinResolver.Fetched official = new PremiumSkinResolver.Fetched("Notch", URL_A, "slim", null);
    private boolean sessionServerDown;

    @BeforeEach
    void setUp() {
        repository = new YuDreamSkinRepository(new InMemoryDocuments(), null);
        service = new YuDreamSkinAppService(repository, null);
        OfficialTextureImporter importer = new OfficialTextureImporter(repository) {
            @Override
            public Optional<String> importOfficialTexture(String url, String type, String model, String ownerId, String name) {
                imports.add(url);
                String hash = "official-" + url.substring(url.lastIndexOf('/') + 1);
                repository.saveTexture(new SkinTexture(hash, OFFICIAL_SKIN_PREFIX + name, type, model, "image/png", 1L,
                        ownerId, false, null, null, 1L));
                return Optional.of(hash);
            }
        };
        resolver = new PremiumSkinResolver(repository, importer, uuid -> {
            if (sessionServerDown) {
                throw new IllegalStateException("down");
            }
            return Optional.of(official);
        }, Executors.newSingleThreadExecutor(), clock::get);
        service.bindPremiumSkinResolver(resolver);
        repository.savePlayer(new SkinPlayer("p1", OWNER, "Alice", "alice", "lib-skin", null, null, 1L,
                SkinPlayer.KIND_OFFLINE, null));
        saveTexture("lib-skin", "skin", OWNER, false, "我的皮肤");
        saveTexture("pub-skin", "skin", OTHER, true, "公开皮肤");
        saveTexture("pub-cape", "cape", OTHER, true, "公开披风");
        saveTexture("priv-skin", "skin", OTHER, false, "私有皮肤");
        saveTexture("legacy-official", "skin", OTHER, true, OfficialTextureImporter.OFFICIAL_SKIN_PREFIX + "Bob");
    }

    @AfterEach
    void tearDown() {
        resolver.shutdown();
    }

    @Test
    void nonPremiumPlayerUsesLibrarySkin() {
        assertEquals("lib-skin", service.findProfileByName("Alice").orElseThrow().skin().hash());
        assertThrows(IllegalStateException.class, () -> service.setSkinSource("Alice", OWNER, "official"));
    }

    @Test
    void premiumPlayerDefaultsToOfficialSkinWithModel() {
        service.linkPremiumUuid("p1", PREMIUM);
        var profile = service.findProfileByName("Alice").orElseThrow();
        assertEquals("official-aaa", profile.skin().hash());
        assertEquals("slim", profile.skin().model());
        assertEquals(PREMIUM, service.premiumUuid("p1").orElseThrow());
    }

    /** 机器人出图取头像用：和别人在游戏里看到的一致。 */
    @Test
    void gameSkinFollowsWhatOthersSeeInGame() {
        service.linkPremiumUuid("p1", PREMIUM);
        resolver.refreshNow(PREMIUM, OWNER);
        var skin = service.findGameSkin(" alice ").orElseThrow();
        assertEquals("official-aaa", skin.hash());
        assertEquals("slim", skin.model());
        assertTrue(service.findGameSkin("Nobody").isEmpty());
        assertTrue(service.findGameSkin("").isEmpty());
        assertTrue(service.findGameSkin(null).isEmpty());
    }

    @Test
    void libraryChoiceOverridesOfficialAndCanSwitchBack() {
        service.linkPremiumUuid("p1", PREMIUM);
        resolver.refreshNow(PREMIUM, OWNER);
        Map<String, Object> view = service.applyTexture("Alice", OWNER, "pub-skin");
        assertEquals("library", view.get("skinSource"));
        assertEquals("pub-skin", service.findProfileByName("Alice").orElseThrow().skin().hash());
        assertTrue(repository.findClosetByUserAndTexture(OWNER, "pub-skin").isPresent());

        service.setSkinSource("Alice", OWNER, "official");
        assertEquals("official-aaa", service.findProfileByName("Alice").orElseThrow().skin().hash());
    }

    @Test
    void capeOnlyChangeKeepsOfficialSkin() {
        service.linkPremiumUuid("p1", PREMIUM);
        resolver.refreshNow(PREMIUM, OWNER);
        service.applyTexture("Alice", OWNER, "pub-cape");
        var profile = service.findProfileByName("Alice").orElseThrow();
        assertEquals("official-aaa", profile.skin().hash());
        assertEquals("pub-cape", profile.cape().hash());
        repository.saveClosetItem(OWNER, "pub-cape", "c");
        service.assignOwnTextures("Alice", OWNER, new AssignTextureCmd("lib-skin", null));
        assertEquals("official-aaa", service.findProfileByName("Alice").orElseThrow().skin().hash());
    }

    @Test
    void officialSkinUpdatesOnlyWhenTextureUrlChanges() {
        service.linkPremiumUuid("p1", PREMIUM);
        resolver.refreshNow(PREMIUM, OWNER);
        resolver.refreshNow(PREMIUM, OWNER);
        assertEquals(List.of(URL_A), imports);

        official = new PremiumSkinResolver.Fetched("Notch", URL_B, null, null);
        clock.addAndGet(PremiumSkinResolver.FRESH_MS + 1);
        resolver.refreshNow(PREMIUM, OWNER);
        assertEquals(List.of(URL_A, URL_B), imports);
        var profile = service.findProfileByName("Alice").orElseThrow();
        assertEquals("official-bbb", profile.skin().hash());
        assertEquals("default", profile.skin().model());
    }

    @Test
    void sessionServerOutageKeepsLastKnownSkin() {
        service.linkPremiumUuid("p1", PREMIUM);
        resolver.refreshNow(PREMIUM, OWNER);
        sessionServerDown = true;
        clock.addAndGet(PremiumSkinResolver.FRESH_MS + 1);
        var cached = resolver.refreshNow(PREMIUM, OWNER);
        assertEquals("unavailable", cached.error());
        assertEquals("official-aaa", service.findProfileByName("Alice").orElseThrow().skin().hash());
    }

    @Test
    void premiumUuidIsUniqueAcrossPlayers() {
        repository.savePlayer(new SkinPlayer("p2", OTHER, "Bob", "bob", null, null, null, 1L, SkinPlayer.KIND_OFFLINE, null));
        service.linkPremiumUuid("p1", PREMIUM);
        assertThrows(IllegalArgumentException.class, () -> service.linkPremiumUuid("p2", PREMIUM));
        assertThrows(IllegalArgumentException.class, () -> service.linkPremiumUuid("p2", "not-a-uuid"));
        service.linkPremiumUuid("p1", "");
        assertTrue(service.premiumUuid("p1").isEmpty() || service.premiumUuid("p1").get() == null);
    }

    @Test
    void galleryListsOnlyPublicUploadsAndApplyChecksVisibility() {
        Map<String, Object> page = service.gallery(OWNER, "", "all", "new", 1, 24);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records = (List<Map<String, Object>>) page.get("records");
        List<Object> hashes = records.stream().map(row -> row.get("hash")).toList();
        assertTrue(hashes.contains("pub-skin"));
        assertTrue(hashes.contains("pub-cape"));
        assertFalse(hashes.contains("priv-skin"));
        assertFalse(hashes.contains("legacy-official"));
        assertFalse(hashes.contains("lib-skin"));
        assertEquals(1, ((List<?>) service.gallery(OWNER, "披风", "all", "new", 1, 24).get("records")).size());
        assertEquals(1, ((List<?>) service.gallery(OWNER, "", "cape", "hot", 1, 24).get("records")).size());
        assertThrows(IllegalArgumentException.class, () -> service.applyTexture("Alice", OWNER, "priv-skin"));
        assertThrows(IllegalArgumentException.class, () -> service.applyTexture("Alice", OTHER, "pub-skin"));
    }

    @Test
    void deletingTextureUsedByOthersUnpublishesInstead() {
        repository.savePlayer(new SkinPlayer("p2", OWNER, "Carl", "carl", null, null, null, 1L, SkinPlayer.KIND_OFFLINE, null));
        service.applyTexture("Alice", OWNER, "pub-skin");
        Map<String, Object> result = service.deleteOwnTexture("pub-skin", OTHER);
        assertEquals(false, result.get("deleted"));
        assertEquals(false, repository.findTextureByHash("pub-skin").orElseThrow().publicAccess());
        assertEquals("pub-skin", repository.findPlayerByName("Alice").orElseThrow().skinHash());

        Map<String, Object> gone = service.deleteOwnTexture("pub-cape", OTHER);
        assertEquals(true, gone.get("deleted"));
        assertTrue(repository.findTextureByHash("pub-cape").isEmpty());
    }

    @Test
    void uploadsListOnlyOwnNonOfficialTextures() {
        List<Map<String, Object>> mine = service.myUploads(OTHER);
        assertEquals(3, mine.size());
        assertNull(mine.stream().filter(row -> "legacy-official".equals(row.get("hash"))).findFirst().orElse(null));
    }

    private void saveTexture(String hash, String type, String uploader, boolean pub, String name) {
        repository.saveTexture(new SkinTexture(hash, name, type, "default", "image/png", 1L, uploader, pub, null, null,
                clock.incrementAndGet()));
    }

    private static final class InMemoryDocuments implements PluginDocumentStore {
        private final Map<String, Map<String, Map<String, Object>>> collections = new LinkedHashMap<>();

        @Override
        public synchronized Map<String, Object> save(String collection, String id, Map<String, Object> document) {
            Map<String, Object> saved = new LinkedHashMap<>(document);
            saved.put("id", id);
            collections.computeIfAbsent(collection, ignored -> new LinkedHashMap<>()).put(id, saved);
            return new LinkedHashMap<>(saved);
        }

        @Override
        public synchronized Optional<Map<String, Object>> findById(String collection, String id) {
            return Optional.ofNullable(collections.getOrDefault(collection, Map.of()).get(id)).map(LinkedHashMap::new);
        }

        @Override
        public synchronized List<Map<String, Object>> findAll(String collection, int page, int size) {
            return collections.getOrDefault(collection, Map.of()).values().stream()
                    .skip((long) (page - 1) * size).limit(size).map(LinkedHashMap::new)
                    .map(document -> (Map<String, Object>) document).toList();
        }

        @Override
        public synchronized List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) {
            return collections.getOrDefault(collection, Map.of()).values().stream()
                    .filter(document -> Objects.equals(document.get(field), value))
                    .skip((long) (page - 1) * size).limit(size).map(LinkedHashMap::new)
                    .map(document -> (Map<String, Object>) document).toList();
        }

        @Override
        public synchronized long count(String collection) {
            return collections.getOrDefault(collection, Map.of()).size();
        }

        @Override
        public synchronized void delete(String collection, String id) {
            Map<String, Map<String, Object>> records = collections.get(collection);
            if (records != null) {
                records.remove(id);
            }
        }
    }
}
