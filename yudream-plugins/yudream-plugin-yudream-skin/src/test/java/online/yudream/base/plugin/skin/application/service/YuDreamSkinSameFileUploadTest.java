package online.yudream.base.plugin.skin.application.service;

import online.yudream.base.plugin.skin.application.cmd.TextureUpdateCmd;
import online.yudream.base.plugin.skin.application.cmd.TextureUploadCmd;
import online.yudream.base.plugin.skin.domain.aggregate.SkinPlayer;
import online.yudream.base.plugin.skin.infrastructure.repository.YuDreamSkinRepository;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 两个玩家上传同一个文件：各有各的名称、类型、手臂和公开设置，互不影响。 */
class YuDreamSkinSameFileUploadTest {

    private static final String A = "10";
    private static final String B = "20";
    private static final String C = "30";

    private final Documents documents = new Documents();
    private final Files files = new Files();
    private YuDreamSkinRepository repository;
    private YuDreamSkinAppService service;

    @BeforeEach
    void setUp() {
        repository = new YuDreamSkinRepository(documents, files);
        service = new YuDreamSkinAppService(repository, null);
        player("a1", A, "Alice");
        player("b1", B, "Bob");
        player("c1", C, "Carol");
    }

    @Test
    void sameFileFromAnotherPlayerKeepsTheFirstUploadUntouched() {
        String png = png(64, 64, 1);
        String hash = upload(A, "甲的皮肤", "slim", png, true);
        assertEquals(hash, upload(B, "乙的皮肤", "default", png, false));

        assertUpload(A, hash, "甲的皮肤", "slim", true);
        assertUpload(B, hash, "乙的皮肤", "default", false);
        Map<String, Object> listed = only(gallery(C, ""));
        assertEquals("甲的皮肤", listed.get("name"));
        assertEquals("Alice", listed.get("uploader"));
    }

    @Test
    void publishingOwnCopyDoesNotPublishTheOtherPlayersPrivateOne() {
        String png = png(64, 64, 2);
        String hash = upload(A, "甲的私有", "default", png, false);
        upload(B, "乙的公开", "default", png, true);

        assertUpload(A, hash, "甲的私有", "default", false);
        Map<String, Object> listed = only(gallery(C, ""));
        assertEquals("乙的公开", listed.get("name"));
        assertEquals("Bob", listed.get("uploader"));
        assertTrue(gallery(C, "甲的").isEmpty());
    }

    @Test
    void editingOwnUploadLeavesTheOtherAlone() {
        String png = png(64, 64, 3);
        String hash = upload(A, "甲", "default", png, true);
        upload(B, "乙", "default", png, true);

        service.updateOwnTexture(hash, B, new TextureUpdateCmd("乙改名", false));
        assertUpload(A, hash, "甲", "default", true);
        assertUpload(B, hash, "乙改名", "default", false);

        service.updateOwnTexture(hash, A, new TextureUpdateCmd("甲改名", false));
        assertUpload(B, hash, "乙改名", "default", false);
        assertTrue(gallery(C, "").isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> service.updateOwnTexture(hash, C, new TextureUpdateCmd("丙", true)));
        assertThrows(IllegalArgumentException.class, () -> service.deleteOwnTexture(hash, C));
    }

    @Test
    void deletingOwnUploadKeepsTheFileWhileTheOtherStillHasIt() {
        String png = png(64, 64, 4);
        String hash = upload(A, "甲", "slim", png, true);
        upload(B, "乙", "default", png, true);
        service.applyTexture("Bob", B, hash);

        assertEquals(true, service.deleteOwnTexture(hash, A).get("deleted"));
        assertTrue(service.myUploads(A).isEmpty());
        assertUpload(B, hash, "乙", "default", true);
        assertTrue(service.readTexture(hash).isPresent());
        assertEquals(hash, repository.findPlayerByName("Bob").orElseThrow().skinHash());
        assertEquals("Bob", only(gallery(C, "")).get("uploader"));

        assertEquals(true, service.deleteOwnTexture(hash, B).get("deleted"));
        assertTrue(service.readTexture(hash).isEmpty());
        assertTrue(files.content.isEmpty());
    }

    @Test
    void secondUploaderDeletingLeavesTheFirstAlone() {
        String png = png(64, 64, 5);
        String hash = upload(A, "甲", "slim", png, true);
        upload(B, "乙", "default", png, false);
        service.applyTexture("Alice", A, hash);

        assertEquals(true, service.deleteOwnTexture(hash, B).get("deleted"));
        assertUpload(A, hash, "甲", "slim", true);
        assertEquals(hash, repository.findPlayerByName("Alice").orElseThrow().skinHash());
        assertTrue(service.findClosetByOwner(B).isEmpty());
        assertTrue(service.readTexture(hash).isPresent());
    }

    @Test
    void armStyleAndTypeStayPerPlayer() {
        String png = png(64, 64, 6);
        String hash = upload(A, "甲", "slim", png, true);
        service.applyTexture("Alice", A, hash);
        service.applyTexture("Carol", C, hash);
        upload(B, "乙", "default", png, false);
        service.applyTexture("Bob", B, hash);

        assertEquals("slim", service.findProfileByName("Alice").orElseThrow().skin().model());
        assertEquals("default", service.findProfileByName("Bob").orElseThrow().skin().model());
        assertEquals("slim", service.findProfileByName("Carol").orElseThrow().skin().model());
        assertEquals("slim", service.gameTextures(uuid("a1")).get("model"));
        assertEquals("default", service.gameTextures(uuid("b1")).get("model"));

        // 64×32 既能当皮肤也能当披风
        String both = png(64, 32, 7);
        String shared = upload(A, "甲的旧版皮肤", "default", both, false);
        service.uploadOwnTexture(new TextureUploadCmd("乙的披风", "cape", "default", "image/png", both, false), B, null);
        assertEquals("skin", closetType(A, shared));
        assertEquals("cape", closetType(B, shared));
        service.applyTexture("Bob", B, shared);
        assertEquals(shared, repository.findPlayerByName("Bob").orElseThrow().capeHash());
    }

    @Test
    void privateUploadCannotBeCollectedByOthersEvenWhenTheFileIsShared() {
        String png = png(64, 64, 8);
        String hash = upload(A, "甲", "default", png, false);
        upload(B, "乙", "default", png, false);
        assertThrows(IllegalArgumentException.class, () -> service.collectTextureToCloset(C, hash, null));
        assertThrows(IllegalArgumentException.class, () -> service.applyTexture("Carol", C, hash));
        assertTrue(service.findVisibleTextures(C, 1, 48).isEmpty());
        assertFalse(service.findVisibleTextures(B, 1, 48).isEmpty());
        // 有自己的上传记录就能加入衣柜
        assertEquals(hash, service.collectTextureToCloset(B, hash, null).textureHash());
    }

    @Test
    void firstUploaderChangingArmStyleDoesNotChangeCollectors() {
        String png = png(64, 64, 9);
        String hash = upload(A, "甲", "slim", png, true);
        // 1.8.0 以前的收藏没有记下类型和手臂
        repository.saveClosetItem(C, hash, "旧收藏");
        repository.savePlayer(repository.findPlayerByName("Carol").orElseThrow().withTextures(hash, null));
        upload(A, "甲", "default", png, true);
        assertEquals("slim", service.findProfileByName("Carol").orElseThrow().skin().model());
        upload(B, "乙", "default", png, false);
        service.deleteOwnTexture(hash, A);
        assertEquals("slim", service.findProfileByName("Carol").orElseThrow().skin().model());
    }

    @Test
    void onlyCollectedMeansUnpublishedInsteadOfDeleted() {
        String hash = upload(A, "甲", "slim", png(64, 64, 10), true);
        service.applyTexture("Carol", C, hash);
        Map<String, Object> result = service.deleteOwnTexture(hash, A);
        assertEquals(false, result.get("deleted"));
        assertEquals(true, result.get("unpublished"));
        assertTrue(service.readTexture(hash).isPresent());
        assertEquals(false, service.findTextureFor(C, hash).orElseThrow().publicAccess());
    }

    @Test
    void adminPrivateHidesEveryCopyAndRenameNeverPublishesAPrivateOne() {
        String png = png(64, 64, 11);
        String hash = upload(A, "甲", "slim", png, false);
        upload(B, "乙", "slim", png, true);
        assertEquals(true, service.listTextures(1, 10).get(0).publicAccess());
        service.updateTexture(hash, new TextureUpdateCmd("管理员改名", true));
        assertUpload(A, hash, "管理员改名", "slim", false);
        assertUpload(B, hash, "乙", "slim", true);
        service.updateTexture(hash, new TextureUpdateCmd("管理员改名", false));
        assertTrue(gallery(C, "").isEmpty());
        service.deleteTexture(hash);
        assertTrue(service.myUploads(B).isEmpty());
        assertTrue(files.content.isEmpty());
    }

    @Test
    void leftoverExtraRecordAfterARollbackIsIgnored() {
        String png = png(64, 64, 12);
        String hash = upload(A, "甲", "slim", png, true);
        upload(B, "乙", "default", png, false);
        // 旧版把主记录覆盖成乙，乙的附加记录还在
        var primary = repository.findTextureByHash(hash).orElseThrow();
        repository.saveTexture(new online.yudream.base.plugin.skin.domain.aggregate.SkinTexture(hash, "乙旧版", "skin", "default",
                "image/png", primary.size(), B, true, primary.objectKey(), null, 5L));
        assertEquals(1, service.myUploads(B).size());
        assertEquals("乙旧版", service.myUploads(B).get(0).get("name"));
        service.removeClosetSkin(A, A + ":" + hash);
        assertEquals(true, service.deleteOwnTexture(hash, B).get("deleted"));
        assertTrue(service.myUploads(B).isEmpty());
        assertTrue(service.readTexture(hash).isEmpty());
    }

    private String upload(String owner, String name, String model, String png, boolean open) {
        return service.uploadOwnTexture(new TextureUploadCmd(name, null, model, "image/png", png, open), owner, null).hash();
    }

    private void assertUpload(String owner, String hash, String name, String model, boolean open) {
        Map<String, Object> row = service.myUploads(owner).stream().filter(r -> hash.equals(r.get("hash"))).findFirst()
                .orElseThrow(() -> new AssertionError(owner + " 的上传记录不见了"));
        assertEquals(name, row.get("name"));
        assertEquals(model, row.get("model"));
        assertEquals(open, row.get("publicAccess"));
    }

    private String closetType(String owner, String hash) {
        return service.findClosetByOwner(owner).stream().filter(i -> hash.equals(i.textureHash())).findFirst().orElseThrow().textureType();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> gallery(String viewer, String q) {
        return (List<Map<String, Object>>) service.gallery(viewer, q, "all", "new", 1, 48).get("records");
    }

    private static Map<String, Object> only(List<Map<String, Object>> rows) {
        assertEquals(1, rows.size());
        return rows.get(0);
    }

    private static String uuid(String id) {
        return (id + "0".repeat(32)).substring(0, 32);
    }

    private void player(String id, String owner, String name) {
        repository.savePlayer(new SkinPlayer(uuid(id), owner, name, name.toLowerCase(), null, null, null, 1L,
                SkinPlayer.KIND_OFFLINE, null));
    }

    static String png(int width, int height, int seed) {
        try {
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            for (int x = 0; x < width; x++) {
                for (int y = 0; y < height; y++) {
                    image.setRGB(x, y, 0xff000000 | (x * 31 + y * 17 + seed * 9973));
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (java.io.IOException error) {
            throw new IllegalStateException(error);
        }
    }

    static final class Files implements PluginFileStore {
        final Map<String, byte[]> content = new LinkedHashMap<>();

        @Override
        public String put(String key, InputStream input, long size, String contentType) {
            try {
                content.put(key, input.readAllBytes());
            } catch (java.io.IOException error) {
                throw new IllegalStateException(error);
            }
            return key;
        }

        @Override
        public PluginStoredFile get(String key) {
            byte[] bytes = content.get(key);
            if (bytes == null) {
                throw new IllegalStateException("missing " + key);
            }
            return new PluginStoredFile(key, "image/png", (long) bytes.length, new ByteArrayInputStream(bytes));
        }

        @Override
        public void delete(String key) {
            content.remove(key);
        }
    }

    static final class Documents implements PluginDocumentStore {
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
