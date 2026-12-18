package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.skin.application.service.YuDreamSkinAppService;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.skin.domain.aggregate.SkinPlayer;
import online.yudream.base.plugin.skin.infrastructure.repository.YuDreamSkinRepository;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 启动器衣柜端点接真实的 yudream-skin 服务（内存存储）。 */
class YmclSkinWardrobeControllerTest {

    private static final long ALICE = 10;
    private static final long BOB = 20;
    private static final String A = "a".repeat(32);
    private static final String B = "b".repeat(32);

    private final YuDreamSkinRepository repository = new YuDreamSkinRepository(documents(), new YmclPdsTestSupport.FileStore());
    private final YuDreamSkinAppService skin = new YuDreamSkinAppService(repository, null);
    private final YmclCapabilitiesController capabilities = new YmclCapabilitiesController("ymcl-adapter", "test",
            new YmclPdsTestSupport.Documents(), () -> "站点", () -> "https://yg.example", () -> true, () -> false, () -> false);
    private final YmclSkinWardrobeController controller = new YmclSkinWardrobeController((PluginContext) Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{PluginContext.class}, (proxy, method, args) -> {
                if ("service".equals(method.getName()) && args[1] == PluginSkinService.class) {
                    return Optional.of(skin);
                }
                throw new UnsupportedOperationException(method.getName());
            }), capabilities);

    YmclSkinWardrobeControllerTest() {
        repository.savePlayer(new SkinPlayer(A, "10", "Alice", "alice", null, null, null, 1L, SkinPlayer.KIND_OFFLINE, null));
        repository.savePlayer(new SkinPlayer(B, "20", "Bob", "bob", null, null, null, 1L, SkinPlayer.KIND_OFFLINE, null));
        capabilities.skinsSection(controller::capabilityNode);
    }

    @Test
    void capabilitiesDeclareOptionalFunctions() {
        assertEquals(Map.of("features", List.of("visibility", "uploads", "library_search"), "public_upload", true),
                capabilities.buildCapabilities("https://yg.example").get("skins"));
        capabilities.skinsSection(() -> {
            throw new NoSuchMethodError("旧版皮肤站");
        });
        assertNull(capabilities.buildCapabilities("https://yg.example").get("skins"));
    }

    @Test
    void uploadDefaultsToPrivateAndReportsVisibility() {
        Map<String, Object> hidden = uploadSkin(ALICE, A, "私有", 1, null);
        assertEquals(false, hidden.get("public"));
        assertEquals(true, uploadSkin(ALICE, A, "公开", 2, true).get("public"));
        Map<String, Object> cape = node(controller.uploadCape(request("POST", "/v1/skins/closet/" + A + "/capes", ALICE,
                Map.of(), "{\"name\":\"披风\",\"public\":true,\"data\":\"" + png(64, 32, 3) + "\"}")), "cape");
        assertEquals(true, cape.get("public"));
        assertEquals(List.of("公开", "披风"), names(library(BOB, Map.of())).stream().sorted().toList());
    }

    @Test
    void libraryFiltersAndPages() {
        uploadSkin(ALICE, A, "星空", 1, true);
        uploadSkin(ALICE, A, "森林", 2, true);
        uploadSkin(BOB, B, "星河", 3, true);
        uploadSkin(BOB, B, "星夜私有", 4, false);
        assertEquals(List.of("星河", "星空"), names(library(ALICE, Map.of("q", "星"))).stream().sorted().toList());
        assertEquals(2, names(library(ALICE, Map.of("q", "alice"))).size());
        assertTrue(names(library(ALICE, Map.of("type", "cape"))).isEmpty());
        Map<String, Object> first = library(ALICE, Map.of("limit", "2"));
        assertEquals(true, first.get("has_more"));
        assertEquals(false, library(ALICE, Map.of("limit", "2", "page", "2")).get("has_more"));
        Map<String, Object> row = items(library(ALICE, Map.of("q", "星河"))).get(0);
        assertEquals("Bob", row.get("uploader"));
        assertEquals(false, row.get("mine"));
        assertEquals(true, row.get("public"));
        assertEquals(0, row.get("uses"));
        assertEquals(400, controller.library(request("GET", "/v1/skins/library", ALICE, Map.of("sort", "x"), null)).status());
    }

    @Test
    void onlyOwnUploadsCanBeEditedOrDeleted() {
        String hash = String.valueOf(uploadSkin(ALICE, A, "甲", 1, true).get("hash"));
        String path = "/v1/skins/uploads/" + hash;
        assertEquals(404, controller.updateUpload(request("PATCH", path, BOB, Map.of(), "{\"name\":\"抢\",\"public\":false}")).status());
        assertEquals(404, controller.deleteUpload(request("DELETE", path, BOB, Map.of(), null)).status());

        uploadSkin(BOB, B, "乙", 1, false);
        Map<String, Object> edited = node(controller.updateUpload(request("PATCH", path, ALICE, Map.of(), "{\"name\":\"甲二\"}")), "texture");
        assertEquals("甲二", edited.get("name"));
        assertEquals(true, edited.get("public"));
        assertTrue(edited.get("uploaded_at") instanceof java.math.BigInteger);
        assertEquals(400, controller.updateUpload(request("PATCH", path, ALICE, Map.of(), "{\"public\":\"yes\"}")).status());
        assertEquals(400, controller.updateUpload(request("PATCH", path, ALICE, Map.of(), "{\"name\":\" \"}")).status());

        assertEquals(Map.of("deleted", true, "unpublished", false),
                controller.deleteUpload(request("DELETE", path, ALICE, Map.of(), null)).body());
        Map<String, Object> bobs = items(body(controller.uploads(request("GET", "/v1/skins/uploads", BOB, Map.of(), null)))).get(0);
        assertEquals("乙", bobs.get("name"));
        assertEquals(false, bobs.get("public"));
    }

    @Test
    void equipChecksOnlyTheItemBeingChanged() {
        String worn = String.valueOf(uploadSkin(ALICE, A, "旧皮肤", 1, false).get("id"));
        equip("{\"skin_id\":\"" + worn + "\",\"cape_id\":null}", 200);
        skin.removeClosetSkin("10", worn);
        String cape = String.valueOf(node(controller.uploadCape(request("POST", "/v1/skins/closet/" + A + "/capes", ALICE,
                Map.of(), "{\"name\":\"披风\",\"data\":\"" + png(64, 32, 2) + "\"}")), "cape").get("id"));
        String hash = worn.substring(worn.indexOf(':') + 1);

        // 正在穿的皮肤已不在衣柜：启动器把 hash:… 原样传回
        Map<String, Object> equipped = equip("{\"skin_id\":\"hash:" + hash + "\",\"cape_id\":\"" + cape + "\"}", 200);
        assertEquals(cape, equipped.get("cape_id"));
        assertEquals(hash, player().skinHash());

        // 省略 = 不变
        String fresh = String.valueOf(uploadSkin(ALICE, A, "新皮肤", 3, false).get("id"));
        skin.removeClosetSkin("10", cape);
        assertEquals(cape.substring(3), equip("{\"skin_id\":\"" + fresh + "\"}", 200).get("cape_id").toString().substring(5));
        assertEquals(fresh.substring(3), player().skinHash());

        // 要换的那件仍然必须在自己的衣柜里，类型也要对
        equip("{\"skin_id\":\"hash:" + "0".repeat(64) + "\"}", 400);
        equip("{\"cape_id\":\"" + fresh + "\"}", 400);
        assertEquals(fresh.substring(3), player().skinHash());
        // null = 卸下
        equip("{\"skin_id\":null,\"cape_id\":null}", 200);
        assertNull(player().skinHash());
        assertNull(player().capeHash());
    }

    private SkinPlayer player() {
        return repository.findPlayerByUuid(A).orElseThrow();
    }

    private Map<String, Object> equip(String json, int status) {
        PluginHttpResponse response = controller.equip(request("POST", "/v1/skins/closet/" + A + "/equip", ALICE, Map.of(), json));
        assertEquals(status, response.status(), () -> String.valueOf(response.body()));
        return status == 200 ? node(response, "equipped") : Map.of();
    }

    private Map<String, Object> uploadSkin(long user, String profile, String name, int seed, Boolean open) {
        return node(controller.upload(request("POST", "/v1/skins/closet/" + profile + "/skins", user, Map.of(),
                "{\"name\":\"" + name + "\",\"model\":\"slim\"" + (open == null ? "" : ",\"public\":" + open)
                        + ",\"data\":\"" + png(64, 64, seed) + "\"}")), "skin");
    }

    private Map<String, Object> library(long user, Map<String, String> query) {
        return body(controller.library(request("GET", "/v1/skins/library", user, query, null)));
    }

    private static List<String> names(Map<String, Object> page) {
        return items(page).stream().map(row -> String.valueOf(row.get("name"))).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(Map<String, Object> page) {
        return (List<Map<String, Object>>) page.get("items");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(PluginHttpResponse response) {
        assertEquals(200, response.status(), () -> String.valueOf(response.body()));
        return (Map<String, Object>) response.body();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> node(PluginHttpResponse response, String key) {
        return (Map<String, Object>) body(response).get(key);
    }

    private static PluginHttpRequest request(String method, String path, long user, Map<String, String> query, String body) {
        Map<String, List<String>> values = new LinkedHashMap<>();
        query.forEach((key, value) -> values.put(key, List.of(value)));
        return new PluginHttpRequest(method, path, Map.of(), values, body, Map.of(), new PluginPrincipal(user, List.of()));
    }

    private static String png(int width, int height, int seed) {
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

    /** 测试用存储不回填 id，真实宿主会：按宿主行为补上。 */
    private static PluginDocumentStore documents() {
        YmclPdsTestSupport.Documents store = new YmclPdsTestSupport.Documents();
        return (PluginDocumentStore) Proxy.newProxyInstance(YmclSkinWardrobeControllerTest.class.getClassLoader(),
                new Class<?>[]{PluginDocumentStore.class}, (proxy, method, args) -> {
                    if ("save".equals(method.getName())) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> document = new LinkedHashMap<>((Map<String, Object>) args[2]);
                        document.put("id", args[1]);
                        args[2] = document;
                    }
                    return method.invoke(store, args);
                });
    }
}
