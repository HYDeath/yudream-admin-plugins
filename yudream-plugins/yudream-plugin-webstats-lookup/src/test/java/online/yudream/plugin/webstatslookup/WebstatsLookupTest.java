package online.yudream.plugin.webstatslookup;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.plugin.webstatslookup.application.RankingIngestService;
import online.yudream.plugin.webstatslookup.application.RankingService;
import online.yudream.plugin.webstatslookup.domain.StatsException;
import online.yudream.plugin.webstatslookup.infrastructure.RankingRepository;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WebstatsLookupTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FakeDocumentStore store = new FakeDocumentStore();
    private final RankingRepository repository = new RankingRepository(store);
    private final RankingIngestService ingest = new RankingIngestService(repository);
    private final RankingService service = new RankingService(repository);

    private static Map<String, Object> row(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) result.put(String.valueOf(pairs[index]), pairs[index + 1]);
        return result;
    }

    private void seed() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("updatedAt", "2026-01-01T00:00:00Z");
        payload.put("rankings", Map.of(
                "mob_kills", List.of(
                        row("uuid", "u1", "name", "阿青", "value", 900, "active", true, "lastSeen", "2026-01-01T00:00:00Z"),
                        row("uuid", "u2", "name", "白露", "value", 1200, "active", false)),
                "play_time", List.of(
                        row("uuid", "u1", "name", "阿青", "value", 41, "active", true))));
        ingest.ingest(json.writeValueAsString(payload));
    }

    @Test
    void metaPublishesLegacyDefinitions() throws Exception {
        seed();
        Map<String, Object> meta = service.meta();
        assertEquals(16, ((List<?>) meta.get("definitions")).size());
        assertNotNull(meta.get("updatedAt"));
    }

    @Test
    void boardSortsByValueAndFiltersInactive() throws Exception {
        seed();
        Map<String, Object> active = service.board("mob_kills", "active", 50, null);
        assertEquals(1, ((List<?>) active.get("rows")).size());
        Map<?, ?> first = (Map<?, ?>) ((List<?>) active.get("rows")).getFirst();
        assertEquals("阿青", first.get("name"));
        assertEquals(1, first.get("rank"));
        assertEquals("900 次", first.get("displayValue"));

        Map<String, Object> history = service.board("mob_kills", "history", 50, null);
        assertEquals(2, ((List<?>) history.get("rows")).size());
        assertEquals("白露", ((Map<?, ?>) ((List<?>) history.get("rows")).getFirst()).get("name"));
    }

    @Test
    void searchFiltersByName() throws Exception {
        seed();
        assertEquals(0, ((List<?>) service.board("mob_kills", "active", 50, "白露").get("rows")).size());
        assertEquals(1, ((List<?>) service.board("mob_kills", "active", 50, "阿").get("rows")).size());
    }

    @Test
    void playerLookupReturnsEveryBoard() throws Exception {
        seed();
        Map<String, Object> data = service.player("阿青", "active");
        assertEquals(16, ((List<?>) data.get("results")).size());
        assertEquals(2L, ((Number) data.get("rankedCount")).longValue());
        Map<?, ?> mob = ((List<?>) data.get("results")).stream()
                .map(item -> (Map<?, ?>) item)
                .filter(item -> "mob_kills".equals(item.get("key"))).findFirst().orElseThrow();
        assertEquals(1, mob.get("rank"));
        assertEquals("900 次", mob.get("displayValue"));
    }

    @Test
    void emptyQueryIsRejected() throws Exception {
        seed();
        assertEquals(400, assertThrows(StatsException.class, () -> service.player("  ", "active")).status());
    }

    @Test
    void unsupportedBoardIsRejectedBeforeAnyWrite() {
        assertEquals(400, assertThrows(StatsException.class, () -> ingest.ingest(
                "{\"rankings\":{\"not_a_board\":[]}}")).status());
        assertEquals(0, repository.count());
    }

    @Test
    void invalidRowIsRejected() {
        assertEquals(400, assertThrows(StatsException.class, () -> ingest.ingest(
                "{\"rankings\":{\"mob_kills\":[{\"value\":5}]}}")).status());
        assertEquals(400, assertThrows(StatsException.class, () -> ingest.ingest(
                "{\"rankings\":{\"mob_kills\":[{\"name\":\"x\",\"value\":-1}]}}")).status());
    }

    @Test
    void reIngestReplacesBoardsInsteadOfAccumulating() throws Exception {
        seed();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("rankings", Map.of("mob_kills", List.of(row("name", "长庚", "value", 1))));
        ingest.ingest(json.writeValueAsString(payload));
        List<?> rows = (List<?>) service.board("mob_kills", "history", 50, null).get("rows");
        assertEquals(1, rows.size());
        assertEquals("长庚", ((Map<?, ?>) rows.getFirst()).get("name"));
        // boards untouched by the second push keep their stored data
        assertEquals(1, ((List<?>) service.board("play_time", "active", 50, null).get("rows")).size());
    }
}
