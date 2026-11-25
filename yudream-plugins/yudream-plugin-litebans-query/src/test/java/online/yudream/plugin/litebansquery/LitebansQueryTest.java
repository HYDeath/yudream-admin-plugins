package online.yudream.plugin.litebansquery;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.litebansquery.application.SnapshotService;
import online.yudream.plugin.litebansquery.bootstrap.LitebansQueryPlugin;
import online.yudream.plugin.litebansquery.infrastructure.SnapshotRepository;
import online.yudream.plugin.litebansquery.domain.SnapshotSchema;
import online.yudream.plugin.litebansquery.interfaces.controller.AdminSnapshotController;
import online.yudream.plugin.litebansquery.interfaces.controller.PublicSnapshotController;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LitebansQueryTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FakeDocumentStore store = new FakeDocumentStore();
    private final SnapshotService service = new SnapshotService(new SnapshotRepository(store), new SnapshotSchema());
    private final PublicSnapshotController publicApi = new PublicSnapshotController(service);
    private final AdminSnapshotController adminApi = new AdminSnapshotController(service);

    private PluginHttpRequest request(String method, String path, Map<String, List<String>> query, String body) {
        return new PluginHttpRequest(method, path, Map.of(), query, body, null);
    }

    private PluginHttpResponse importHistory(List<Map<String, Object>> records, long snapshotAt) throws Exception {
        return adminApi.importRecords(request("POST", "/admin/import", Map.of(), json.writeValueAsString(
                Map.of("records", records, "snapshotAt", snapshotAt, "source", "legacy-public-api"))));
    }

    private static Map<String, Object> record(String id, String type, String player, String uuid, long time) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id); row.put("type", type); row.put("playerName", player); row.put("uuid", uuid);
        row.put("reason", "test"); row.put("time", time); row.put("until", -1L); row.put("active", true);
        row.put("staffName", "operator"); row.put("staffUuid", "staff-secret");
        row.put("removedByName", "moderator"); row.put("removedByUuid", "remove-secret");
        row.put("removedByDate", 4000L); row.put("removedReason", "appeal"); row.put("evidenceCount", 1L);
        return row;
    }

    @Test
    void metadataPermissionsAndOnEnableAreSnapshotOnly() {
        PluginSpec spec = LitebansQueryPlugin.class.getAnnotation(PluginSpec.class);
        assertEquals("litebans-query", spec.code());
        assertEquals("0.1.2", spec.version());
        PluginPermission permission = LitebansQueryPlugin.class.getAnnotation(PluginPermissions.class).value()[0];
        assertEquals("plugin:litebans-query:manage", permission.code());
        assertEquals(3, countEndpoints(PublicSnapshotController.class));
        assertEquals(2, countEndpoints(AdminSnapshotController.class));

        List<Object> controllers = new ArrayList<>();
        PluginContext context = (PluginContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PluginContext.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "documents" -> store;
                    case "registerHttpController" -> { controllers.add(args[0]); yield null; }
                    default -> throw new AssertionError("Unexpected host capability: " + method.getName());
                });
        new LitebansQueryPlugin().onEnable(context);
        assertEquals(2, controllers.size());
        assertEquals(0, store.reads);
        assertEquals(0, store.saves);
    }

    @Test
    void anonymousStatusAndHistoryRejectUnconfiguredSnapshot() {
        PluginHttpResponse status = publicApi.status(request("GET", "/public/status", Map.of(), null));
        assertEquals(200, status.status());
        assertEquals(false, ((Map<?, ?>) status.body()).get("configured"));
        assertEquals(0L, ((Map<?, ?>) status.body()).get("total"));
        PluginHttpResponse history = publicApi.history(request("GET", "/public/history", Map.of(), null));
        assertEquals(503, history.status());
        assertFalse(history.wrapped());
        assertEquals("SNAPSHOT_NOT_CONFIGURED", ((Map<?, ?>) history.body()).get("code"));
    }

    @Test
    void importsMixedTypesFiltersCaseInsensitivelyPaginatesAndKeepsIdsStrings() throws Exception {
        store.hostForcesDocumentId = true;
        List<Map<String, Object>> rows = List.of(
                record("9223372036854775808", "ban", "Alice", "UUID-A", 3000),
                record("10", "mute", "BobBuilder", "UUID-B", 2000),
                record("2", "warn", "AliceTwo", "UUID-C", 1000),
                record("3", "kick", "Other", "UUID-D", 500));
        PluginHttpResponse imported = importHistory(rows, 123456L);
        assertEquals(200, imported.status());
        assertEquals(4, ((SnapshotService.ImportResult) imported.body()).inserted());

        PluginHttpResponse response = publicApi.history(request("GET", "/public/history",
                Map.of("player", List.of("ALICE"), "page", List.of("1"), "limit", List.of("1")), null));
        assertEquals(200, response.status());
        Map<?, ?> body = (Map<?, ?>) response.body();
        assertEquals(2L, body.get("total"));
        assertEquals(1, body.get("limit"));
        Map<?, ?> first = (Map<?, ?>) ((List<?>) body.get("rows")).getFirst();
        assertEquals("9223372036854775808", first.get("id"));
        assertEquals("operator", first.get("staffName"));
        assertEquals("staff-secret", first.get("staffUuid"));
        assertEquals("remove-secret", first.get("removedByUuid"));
        assertEquals("appeal", first.get("removedReason"));
        assertEquals(Map.of("bans", 1L, "mutes", 0L, "warns", 1L, "kicks", 0L), body.get("stats"));
        assertEquals(123456L, body.get("snapshotAt"));
    }

    @Test
    void conflictingBatchPreflightsWithoutWritingAndEquivalentDuplicateSkips() throws Exception {
        Map<String, Object> first = record("1", "ban", "Alice", "U", 100);
        assertEquals(200, importHistory(List.of(first), 100).status());
        int writes = store.saves;
        Map<String, Object> changed = record("1", "ban", "Changed", "U", 100);
        assertEquals(409, importHistory(List.of(record("2", "kick", "New", "K", 200), changed), 200).status());
        assertEquals(writes, store.saves);
        PluginHttpResponse equivalent = importHistory(List.of(first, first), 300);
        assertEquals(200, equivalent.status());
        assertEquals(2, ((SnapshotService.ImportResult) equivalent.body()).skipped());
    }

    @Test
    void numericRoundTripFromBsonInt32RemainsIdempotentForHistoryAndEvidence() throws Exception {
        store.roundTripNumbers = true;
        store.hostForcesDocumentId = true;
        Map<String, Object> history = record("1", "ban", "Alice", "U", 100);
        assertEquals(1, ((SnapshotService.ImportResult) importHistory(List.of(history), 100).body()).inserted());
        assertEquals(1, ((SnapshotService.ImportResult) importHistory(List.of(history), 100).body()).skipped());

        Map<String, Object> evidence = Map.of("caseType", "ban", "caseId", "1", "id", "proof-1",
                "description", "public proof", "images", List.of("https://example.test/proof.png"), "createdAt", 42L);
        String body = json.writeValueAsString(Map.of("records", List.of(evidence), "snapshotAt", 100L,
                "source", "legacy-public-api"));
        assertEquals(1, ((SnapshotService.ImportResult) adminApi.importEvidence(request("POST", "/admin/evidence/import", Map.of(), body)).body()).inserted());
        assertEquals(1, ((SnapshotService.ImportResult) adminApi.importEvidence(request("POST", "/admin/evidence/import", Map.of(), body)).body()).skipped());
    }

    @Test
    void restoresLegacyHostOverwrittenIdsForExistingHistoryAndEvidence() throws Exception {
        store.hostForcesDocumentId = true;
        Map<String, Object> legacyHistory = record("1", "ban", "Alice", "U", 100);
        legacyHistory.put("id", "ban:1");
        store.seed(SnapshotRepository.RECORDS, "ban:1", legacyHistory);

        Map<String, Object> legacyEvidence = new LinkedHashMap<>();
        legacyEvidence.put("caseType", "ban");
        legacyEvidence.put("caseId", "1");
        legacyEvidence.put("id", "ban:1:proof-1");
        legacyEvidence.put("description", "public proof");
        legacyEvidence.put("images", List.of("https://example.test/proof.png"));
        legacyEvidence.put("createdAt", 42L);
        store.seed(SnapshotRepository.EVIDENCE, "ban:1:proof-1", legacyEvidence);

        assertEquals(0, ((SnapshotService.ImportResult) importHistory(
                List.of(record("1", "ban", "Alice", "U", 100)), 100).body()).inserted());
        Map<?, ?> history = (Map<?, ?>) publicApi.history(request("GET", "/public/history", Map.of(), null)).body();
        assertEquals("1", ((Map<?, ?>) ((List<?>) history.get("rows")).getFirst()).get("id"));

        Map<String, Object> evidence = Map.of("caseType", "ban", "caseId", "1", "id", "proof-1",
                "description", "public proof", "images", List.of("https://example.test/proof.png"), "createdAt", 42L);
        String body = json.writeValueAsString(Map.of("records", List.of(evidence), "snapshotAt", 100L,
                "source", "legacy-public-api"));
        assertEquals(0, ((SnapshotService.ImportResult) adminApi.importEvidence(
                request("POST", "/admin/evidence/import", Map.of(), body)).body()).inserted());
        Map<?, ?> publicEvidence = ((List<Map<?, ?>>) publicApi.evidence(request("GET", "/public/evidence",
                Map.of("type", List.of("ban"), "id", List.of("1")), null)).body()).getFirst();
        assertEquals("proof-1", publicEvidence.get("id"));
    }

    @Test
    void evidenceImportAndPublicProjectionRejectUnsafeImages() throws Exception {
        store.hostForcesDocumentId = true;
        Map<String, Object> evidence = Map.of("caseType", "ban", "caseId", "1", "id", "proof-1",
                "description", "public proof", "images", List.of("https://example.test/proof.png"), "createdAt", 42L);
        String body = json.writeValueAsString(Map.of("records", List.of(evidence), "snapshotAt", 900L,
                "source", "legacy-public-api"));
        assertEquals(200, adminApi.importEvidence(request("POST", "/admin/evidence/import", Map.of(), body)).status());
        PluginHttpResponse response = publicApi.evidence(request("GET", "/public/evidence",
                Map.of("type", List.of("ban"), "id", List.of("1")), null));
        assertEquals(200, response.status());
        Map<?, ?> output = ((List<Map<?, ?>>) response.body()).getFirst();
        assertEquals("proof-1", output.get("id"));
        assertFalse(output.containsKey("_source"));

        Map<String, Object> unsafe = new LinkedHashMap<>(evidence);
        unsafe.put("images", List.of("https://user:password@example.test/proof.png"));
        assertEquals(400, adminApi.importEvidence(request("POST", "/admin/evidence/import", Map.of(),
                json.writeValueAsString(Map.of("records", List.of(unsafe), "snapshotAt", 901L,
                        "source", "legacy-public-api")))).status());
    }

    @Test
    void evidenceDoesNotConfigureHistoryUntilHistoryImport() throws Exception {
        Map<String, Object> evidence = Map.of("caseType", "ban", "caseId", "1", "id", "proof-1",
                "description", "public proof", "images", List.of("https://example.test/proof.png"), "createdAt", 42L);
        String evidenceBody = json.writeValueAsString(Map.of("records", List.of(evidence), "snapshotAt", 900L,
                "source", "legacy-public-api"));
        assertEquals(200, adminApi.importEvidence(request("POST", "/admin/evidence/import", Map.of(), evidenceBody)).status());
        assertEquals(false, ((Map<?, ?>) publicApi.status(request("GET", "/public/status", Map.of(), null)).body()).get("configured"));
        assertEquals(503, publicApi.history(request("GET", "/public/history", Map.of(), null)).status());

        assertEquals(200, importHistory(List.of(record("1", "ban", "Alice", "U", 100)), 901L).status());
        assertEquals(true, ((Map<?, ?>) publicApi.status(request("GET", "/public/status", Map.of(), null)).body()).get("configured"));
        assertEquals(200, publicApi.history(request("GET", "/public/history", Map.of(), null)).status());
    }

    @Test
    void explicitSourceAndStrictWhitelistAreRequired() throws Exception {
        String body = "{\"records\":[{\"id\":\"1\",\"type\":\"ban\",\"time\":1,\"active\":true}],\"snapshotAt\":1,\"source\":\"other\"}";
        assertEquals(400, adminApi.importRecords(request("POST", "/admin/import", Map.of(), body)).status());
        String forbidden = "{\"records\":[{\"id\":\"1\",\"type\":\"ban\",\"time\":1,\"active\":true,\"password\":\"x\"}],\"snapshotAt\":1,\"source\":\"legacy-public-api\"}";
        assertEquals(400, adminApi.importRecords(request("POST", "/admin/import", Map.of(), forbidden)).status());
        assertEquals(0, store.saves);
    }

    private static int countEndpoints(Class<?> controller) {
        int count = 0;
        for (var method : controller.getDeclaredMethods()) if (method.isAnnotationPresent(PluginHttpEndpoint.class)) count++;
        return count;
    }
}
