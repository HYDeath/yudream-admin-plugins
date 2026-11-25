package online.yudream.plugin.marriagelookup;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.plugin.marriagelookup.application.MarriageImportService;
import online.yudream.plugin.marriagelookup.application.MarriageService;
import online.yudream.plugin.marriagelookup.domain.MarriageException;
import online.yudream.plugin.marriagelookup.infrastructure.MarriageRepository;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MarriageLookupTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FakeDocumentStore store = new FakeDocumentStore();
    private final MarriageRepository repository = new MarriageRepository(store);
    private final MarriageImportService imports = new MarriageImportService(repository);
    private final MarriageService service = new MarriageService(repository);

    private static Map<String, Object> row(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) result.put(String.valueOf(pairs[index]), pairs[index + 1]);
        return result;
    }

    private void seed() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("marriages", List.of(
                row("id", 1, "first_name", "阿青", "second_name", "小满", "state", "MARRIED",
                        "married_at", 1735689600, "bond_value", 320, "total_bond_value", 900,
                        "bond_level", 4, "bond_level_name", "同心", "bond_next_value", 500,
                        "together_seconds", 7200, "first_vowed", 1, "second_vowed", 1),
                row("id", 2, "first_name", "白露", "second_name", "长庚", "state", "PREPARING",
                        "married_at", 0, "bond_value", 10, "total_bond_value", 10),
                row("id", 3, "first_name", "春分", "second_name", "谷雨", "state", "MARRIED",
                        "married_at", 1735776000, "bond_value", 640, "total_bond_value", 1200,
                        "bond_level", 6, "bond_level_name", "比翼", "bond_next_value", 800)));
        payload.put("gifts", List.of(
                Map.of("id", 11, "marriage_id", 1, "from_name", "路人甲", "item", "同心结", "created_at", 1735690000)));
        payload.put("divorces", List.of(
                Map.of("id", 21, "marriage_id", 9, "requester_name", "旧友", "type", "HELI",
                        "first_name", "甲乙", "second_name", "丙丁", "created_at", 1735700000)));
        imports.importSnapshot(json.writeValueAsString(payload));
    }

    @Test
    void listDefaultsToMarriedAndSurvivesHostIdRewrite() throws Exception {
        seed();
        List<Map<String, Object>> rows = service.list(null, 30);
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(row -> "已合卺".equals(row.get("stateText"))));
        // The host forces id = storage key on save; the business id must still come back as a string.
        assertEquals(List.of("3", "1"), rows.stream().map(row -> String.valueOf(row.get("id"))).toList());
    }

    @Test
    void rankOrdersByBondAndSupportsLegacyTypes() throws Exception {
        seed();
        assertEquals("3", String.valueOf(service.rank("bond", 50).getFirst().get("id")));
        assertEquals("3", String.valueOf(service.rank("level", 50).getFirst().get("id")));
        assertEquals(List.of("1", "3"), service.rank("days", 50).stream()
                .map(row -> String.valueOf(row.get("id"))).toList());
    }

    @Test
    void overviewCountsEveryStateAndKeepsLatest() throws Exception {
        seed();
        Map<String, Object> overview = service.overview();
        assertEquals(3, overview.get("totalCount"));
        assertEquals(2, overview.get("marriedCount"));
        assertEquals(1, overview.get("preparingCount"));
        assertEquals(2, ((List<?>) overview.get("levelTop")).size());
        Map<?, ?> latest = (Map<?, ?>) ((List<?>) overview.get("latest")).getFirst();
        assertEquals("3", String.valueOf(latest.get("id")));
    }

    @Test
    void playerLookupIsCaseInsensitiveAndReportsMissing() throws Exception {
        seed();
        Map<String, Object> found = service.player("阿青");
        assertEquals("小满", found.get("secondName"));
        assertEquals(320, ((Number) found.get("bondValue")).intValue());
        assertEquals("同心 Lv.4", found.get("levelText"));
        assertNotNull(found.get("rankings"));
        assertEquals(1, ((List<?>) found.get("gifts")).size());
        MarriageException missing = assertThrows(MarriageException.class, () -> service.player("查无此人"));
        assertEquals(404, missing.status());
    }

    @Test
    void invalidStateIsRejected() throws Exception {
        seed();
        assertEquals(400, assertThrows(MarriageException.class, () -> service.list("WHATEVER", 30)).status());
    }

    @Test
    void importIsIdempotentAcrossRepeats() throws Exception {
        seed();
        String body = json.writeValueAsString(Map.of("marriages", List.of(
                Map.of("id", 1, "first_name", "阿青", "second_name", "小满", "state", "MARRIED"))));
        imports.importSnapshot(body);
        imports.importSnapshot(body);
        assertEquals(3, service.list("ALL", 100).size());
    }

    @Test
    void unknownImportFieldIsRejectedBeforeAnyWrite() {
        assertEquals(400, assertThrows(MarriageException.class, () -> imports.importSnapshot(
                "{\"marriages\":[{\"id\":1,\"undeclared\":1}]}")).status());
        assertEquals(0, service.list("ALL", 10).size());
    }

    @Test
    void publicViewNeverExposesUuids() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("marriages", List.of(Map.of("id", 7, "first_uuid", "should-not-leak",
                "second_uuid", "also-hidden", "first_name", "甲", "second_name", "乙", "state", "MARRIED")));
        imports.importSnapshot(json.writeValueAsString(payload));
        Map<String, Object> row = service.list("ALL", 10).getFirst();
        assertFalse(row.containsKey("first_uuid"));
        assertFalse(row.toString().contains("should-not-leak"));
    }
}
