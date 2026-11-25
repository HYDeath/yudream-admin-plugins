package online.yudream.plugin.webstatslookup.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import online.yudream.plugin.webstatslookup.domain.RankingDefinitions;
import online.yudream.plugin.webstatslookup.domain.StatsException;
import online.yudream.plugin.webstatslookup.infrastructure.RankingRepository;

/**
 * Ingest of the payload that YG-WebStats pushes from the game servers.
 *
 * <p>The payload shape is fixed by the game plugin ({@code updatedAt} + {@code rankings}).
 * Each accepted batch replaces all boards so a board that disappears from the source cannot
 * linger as stale data.</p>
 */
public final class RankingIngestService {
    private static final int MAX_ROWS_PER_BOARD = 2000;

    private final RankingRepository repository;
    private final ObjectMapper json = new ObjectMapper();

    public RankingIngestService(RankingRepository repository) {
        this.repository = repository;
    }

    public Map<String, Object> ingest(String body) {
        if (body == null || body.isEmpty() || body.length() > 8 * 1024 * 1024) {
            throw new StatsException(400, "INVALID_PAYLOAD", "请求正文为空或超过 8 Mi 字符");
        }
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JsonProcessingException e) {
            throw new StatsException(400, "INVALID_PAYLOAD", "排行榜数据格式不正确");
        }
        JsonNode rankings = root == null ? null : root.get("rankings");
        if (rankings == null || !rankings.isObject()) {
            throw new StatsException(400, "INVALID_PAYLOAD", "排行榜数据格式不正确");
        }

        Map<String, List<Map<String, Object>>> boards = new LinkedHashMap<>();
        rankings.fields().forEachRemaining(entry -> {
            String key = entry.getKey();
            if (!RankingDefinitions.KEYS.contains(key)) {
                throw new StatsException(400, "INVALID_PAYLOAD", "包含不支持的榜单：" + key);
            }
            JsonNode rows = entry.getValue();
            if (!rows.isArray() || rows.size() > MAX_ROWS_PER_BOARD) {
                throw new StatsException(400, "INVALID_PAYLOAD", "榜单 " + key + " 行数不合法");
            }
            List<Map<String, Object>> parsed = new ArrayList<>();
            for (JsonNode row : rows) parsed.add(row(key, row));
            boards.put(key, parsed);
        });

        // Server time wins: a game host with a skewed clock must not overwrite the accepted timestamp.
        String acceptedAt = Instant.now().toString();
        for (Map.Entry<String, List<Map<String, Object>>> board : boards.entrySet()) {
            Map<String, Object> document = new LinkedHashMap<>();
            document.put("key", board.getKey());
            document.put("rows", board.getValue());
            document.put("updatedAt", acceptedAt);
            repository.saveRanking(board.getKey(), document);
        }
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("updatedAt", acceptedAt);
        meta.put("boards", List.copyOf(boards.keySet()));
        repository.saveMeta(meta);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("updatedAt", acceptedAt);
        result.put("boards", boards.size());
        result.put("rows", boards.values().stream().mapToInt(List::size).sum());
        return result;
    }

    private Map<String, Object> row(String board, JsonNode row) {
        if (row == null || !row.isObject()) {
            throw new StatsException(400, "INVALID_PAYLOAD", "榜单 " + board + " 存在无效行");
        }
        String name = firstText(row, "name", "player", "mc_id", "playerName");
        long value = firstValue(row, "value", "count", "amount");
        if (name.isEmpty() || name.length() > 64) {
            throw new StatsException(400, "INVALID_PAYLOAD", "榜单 " + board + " 存在无效玩家");
        }
        if (value < 0) {
            throw new StatsException(400, "INVALID_PAYLOAD", "榜单 " + board + " 存在无效数值");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("uuid", text(row, "uuid"));
        result.put("name", name);
        result.put("value", value);
        result.put("active", !row.has("active") || row.get("active").asBoolean(true));
        result.put("lastSeen", row.hasNonNull("lastSeen") ? row.get("lastSeen").asText() : null);
        return result;
    }

    private static String firstText(JsonNode row, String... fields) {
        for (String field : fields) {
            if (row.hasNonNull(field)) {
                String text = row.get(field).asText("").trim();
                if (!text.isEmpty()) return text;
            }
        }
        return "";
    }

    private static long firstValue(JsonNode row, String... fields) {
        for (String field : fields) {
            if (row.hasNonNull(field) && row.get(field).isNumber()) return row.get(field).asLong();
        }
        throw new StatsException(400, "INVALID_PAYLOAD", "榜单行缺少数值");
    }

    private static String text(JsonNode row, String field) {
        return row.hasNonNull(field) ? row.get(field).asText("") : "";
    }

    public static Set<String> acceptedKeys() {
        return RankingDefinitions.KEYS;
    }
}
