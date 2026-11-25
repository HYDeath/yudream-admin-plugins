package online.yudream.plugin.webstatslookup.application;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.plugin.webstatslookup.domain.RankingDefinitions;
import online.yudream.plugin.webstatslookup.infrastructure.RankingRepository;

/**
 * Read side of the ranking snapshot.
 *
 * <p>The old website asked for one board at a time plus a per-player view across all boards, so
 * both are served from the same stored payload. Rows keep the legacy field names
 * ({@code rank, name, value, active, lastSeen, displayValue}).</p>
 */
public final class RankingService {
    private final RankingRepository repository;

    public RankingService(RankingRepository repository) {
        this.repository = repository;
    }

    public Map<String, Object> meta() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("definitions", RankingDefinitions.meta());
        result.put("refreshMinutes", 5);
        result.put("updatedAt", updatedAt());
        return result;
    }

    public Map<String, Object> board(String type, String mode, int limit, String search) {
        RankingDefinitions.Definition definition = RankingDefinitions.of(type);
        List<Map<String, Object>> rows = rows(definition.key());
        if (!"history".equals(mode)) rows.removeIf(row -> !active(row));

        String needle = search == null ? "" : search.trim().toLowerCase();
        if (!needle.isEmpty()) {
            rows.removeIf(row -> !String.valueOf(row.get("name")).toLowerCase().contains(needle));
        }
        rows.sort(Comparator.comparingLong((Map<String, Object> row) -> value(row)).reversed());

        List<Map<String, Object>> projected = new ArrayList<>();
        int bound = Math.max(1, Math.min(200, limit));
        for (int index = 0; index < rows.size() && index < bound; index++) {
            projected.add(project(rows.get(index), index + 1, definition));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", definition.key());
        result.put("title", definition.title());
        result.put("group", definition.group());
        result.put("unit", definition.unit());
        result.put("mode", "history".equals(mode) ? "history" : "active");
        result.put("updatedAt", updatedAt());
        result.put("total", rows.size());
        result.put("rows", projected);
        return result;
    }

    /** Name or UUID lookup, mirroring the legacy {@code /api/rankings/player/:name} contract. */
    public Map<String, Object> player(String query, String mode) {
        String needle = query == null ? "" : query.trim();
        if (needle.isEmpty()) {
            throw new online.yudream.plugin.webstatslookup.domain.StatsException(400, "INVALID_QUERY", "请提供玩家名");
        }
        String lower = needle.toLowerCase();
        List<Map<String, Object>> results = new ArrayList<>();
        String matchedName = needle;
        for (RankingDefinitions.Definition definition : RankingDefinitions.ALL) {
            List<Map<String, Object>> rows = rows(definition.key());
            if (!"history".equals(mode)) rows.removeIf(row -> !active(row));
            rows.sort(Comparator.comparingLong((Map<String, Object> row) -> value(row)).reversed());
            Integer rank = null;
            long found = 0;
            for (int index = 0; index < rows.size(); index++) {
                Map<String, Object> row = rows.get(index);
                String name = String.valueOf(row.get("name"));
                boolean hit = name.toLowerCase().equals(lower)
                        || String.valueOf(row.get("uuid")).equalsIgnoreCase(needle);
                if (hit) {
                    rank = index + 1;
                    found = value(row);
                    matchedName = name;
                    break;
                }
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("key", definition.key());
            entry.put("title", definition.title());
            entry.put("group", definition.group());
            entry.put("unit", definition.unit());
            entry.put("rank", rank);
            entry.put("value", (int) Math.min(Integer.MAX_VALUE, Math.max(0, found)));
            entry.put("displayValue", rank == null ? "未上榜" : RankingDefinitions.display(found, definition.unit()));
            results.add(entry);
        }
        Map<String, Object> player = new LinkedHashMap<>();
        player.put("name", matchedName);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("player", player);
        result.put("rankedCount", results.stream().filter(entry -> entry.get("rank") != null).count());
        result.put("updatedAt", updatedAt());
        result.put("mode", "history".equals(mode) ? "history" : "active");
        result.put("results", results);
        return result;
    }

    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("mode", "push");
        result.put("updatedAt", updatedAt());
        result.put("boards", repository.count());
        return result;
    }

    private String updatedAt() {
        Object value = repository.meta().map(meta -> meta.get("updatedAt")).orElse(null);
        return value == null ? null : String.valueOf(value);
    }

    private List<Map<String, Object>> rows(String key) {
        Object stored = repository.ranking(key).map(document -> document.get("rows")).orElse(List.of());
        List<Map<String, Object>> result = new ArrayList<>();
        if (stored instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    map.forEach((field, value) -> row.put(String.valueOf(field), value));
                    result.add(row);
                }
            }
        }
        return result;
    }

    private static Map<String, Object> project(Map<String, Object> row, int rank, RankingDefinitions.Definition definition) {
        long value = value(row);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rank", rank);
        result.put("name", String.valueOf(row.get("name")));
        // int, not long: the host serializes Long as a JSON string (long-ID safety rule).
        result.put("value", (int) Math.min(Integer.MAX_VALUE, Math.max(0, value)));
        result.put("displayValue", RankingDefinitions.display(value, definition.unit()));
        result.put("active", active(row));
        result.put("lastSeen", row.get("lastSeen"));
        return result;
    }

    private static boolean active(Map<String, Object> row) {
        Object value = row.get("active");
        if (value instanceof Boolean bool) return bool;
        return value == null || !"false".equalsIgnoreCase(String.valueOf(value));
    }

    private static long value(Map<String, Object> row) {
        Object value = row.get("value");
        if (value instanceof Number number) return number.longValue();
        if (value == null) return 0;
        try {
            return new BigDecimal(String.valueOf(value).trim()).longValue();
        } catch (RuntimeException malformed) {
            return 0;
        }
    }
}
