package online.yudream.plugin.websitebridge;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.plugin.websitebridge.application.ContentImportService;
import online.yudream.plugin.websitebridge.application.PublicBridgeService;
import online.yudream.plugin.websitebridge.application.ServerPing;
import online.yudream.plugin.websitebridge.application.SettingsService;
import online.yudream.plugin.websitebridge.domain.BridgeException;
import online.yudream.plugin.websitebridge.infrastructure.BridgeRepository;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WebsiteBridgeTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FakeDocumentStore store = new FakeDocumentStore();
    private final BridgeRepository repository = new BridgeRepository(store);
    private final SettingsService settings = new SettingsService(store);
    private final ContentImportService imports = new ContentImportService(repository);
    private final PublicBridgeService service = new PublicBridgeService(repository, imports, settings);

    private static Map<String, Object> row(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) result.put(String.valueOf(pairs[index]), pairs[index + 1]);
        return result;
    }

    @Test
    void statusReportsUnconfiguredInsteadOfPretendingOffline() throws Exception {
        Map<String, Object> status = service.serverStatus();
        assertEquals(false, status.get("online"));
        assertEquals(false, status.get("configured"));
    }

    @Test
    void staffImportRejectsUnknownFieldsAndDropsUuids() throws Exception {
        String body = json.writeValueAsString(Map.of("groups", List.of(
                row("id", 1, "display_name", "管理层", "tag_color", "#1289F4", "tier", 3, "sort_order", 10,
                        "members", List.of(row("name", "阿青", "uuid", "should-not-leak", "title", "服主"))))));
        assertEquals(1, imports.importStaff(body).get("groups"));

        List<Map<String, Object>> wall = service.staff();
        assertEquals(1, wall.size());
        assertFalse(wall.getFirst().toString().contains("should-not-leak"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> members = (List<Map<String, Object>>) wall.getFirst().get("members");
        assertEquals("阿青", members.getFirst().get("name"));

        assertEquals(400, assertThrows(BridgeException.class, () -> imports.importStaff(
                "{\"groups\":[{\"id\":1,\"lp_group\":\"admin\"}]}")).status());
    }

    @Test
    void staffIsOrderedByTierThenSortOrder() throws Exception {
        imports.importStaff(json.writeValueAsString(Map.of("groups", List.of(
                row("id", 1, "display_name", "低", "tier", 1, "sort_order", 99),
                row("id", 2, "display_name", "高", "tier", 5, "sort_order", 0)))));
        assertEquals(List.of("2", "1"), service.staff().stream().map(row -> String.valueOf(row.get("id"))).toList());
    }

    @Test
    void galleryHidesItemsWithoutImagesAndSortsByOrder() throws Exception {
        imports.importGallery(json.writeValueAsString(Map.of("items", List.of(
                row("id", "a", "title", "有图后", "image", "https://example/a.png", "order", 2),
                row("id", "b", "title", "无图", "image", "", "order", 1),
                row("id", "c", "title", "有图前", "image", "https://example/c.png", "order", 1)))));
        List<Map<String, Object>> gallery = service.gallery();
        assertEquals(List.of("c", "a"), gallery.stream().map(item -> String.valueOf(item.get("id"))).toList());
    }

    @Test
    void galleryImportValidatesRowsBeforeWriting() {
        assertEquals(400, assertThrows(BridgeException.class, () -> imports.importGallery(
                "{\"items\":[{\"id\":1,\"image\":\"x\",\"undeclared\":true}]}")).status());
        assertEquals(0, repository.count(BridgeRepository.GALLERY));
    }

    @Test
    void statusTargetRejectsInvalidPort() {
        assertEquals(400, assertThrows(BridgeException.class, () -> imports.importServerStatus(
                "{\"host\":\"mcnb.cn\",\"port\":99999}")).status());
        assertEquals(400, assertThrows(BridgeException.class, () -> imports.importServerStatus(
                "{\"host\":\"\",\"port\":25565}")).status());
    }

    @Test
    void settingsRejectUndeclaredKeysAndEnforceRanges() {
        assertEquals(400, assertThrows(BridgeException.class,
                () -> settings.update(Map.of("nope", 1))).status());
        assertEquals(400, assertThrows(BridgeException.class,
                () -> settings.update(Map.of("status.cacheSeconds", 1))).status());
        assertEquals(60, settings.update(Map.of("status.cacheSeconds", 60)).get("status.cacheSeconds"));
        assertEquals(60, settings.integer("status.cacheSeconds"));
    }

    @Test
    void pingParserHandlesVanillaAndMalformedPayloads() {
        ServerPing.Result ok = ServerPing.parse(
                "{\"version\":{\"name\":\"1.21.4\",\"protocol\":769},\"players\":{\"max\":100,\"online\":3}}");
        assertTrue(ok.online());
        assertEquals(3, ok.players());
        assertEquals(100, ok.max());
        assertEquals("1.21.4", ok.version());

        ServerPing.Result empty = ServerPing.parse("{\"players\":{}}");
        assertTrue(empty.online());
        assertEquals(0, empty.players());
    }

    @Test
    void pingFailsCleanlyWhenNothingListens() {
        ServerPing.Result result = ServerPing.ping("127.0.0.1", 1, 300, 32768);
        assertFalse(result.online());
        assertNotNull(result.error());
    }
}
