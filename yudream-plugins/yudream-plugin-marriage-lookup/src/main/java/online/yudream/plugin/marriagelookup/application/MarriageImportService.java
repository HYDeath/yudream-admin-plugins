package online.yudream.plugin.marriagelookup.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import online.yudream.plugin.marriagelookup.domain.MarriageException;
import online.yudream.plugin.marriagelookup.infrastructure.MarriageRepository;

/**
 * Explicit snapshot import.
 *
 * <p>Accepts already-scrubbed rows produced from the game plugin's tables. Validation happens for
 * the whole batch before any write, records are keyed by their business id, and re-importing the
 * same batch is idempotent.</p>
 */
public final class MarriageImportService {
    private static final int MAX_BATCH = 5000;
    private static final Set<String> MARRIAGE_FIELDS = Set.of(
            "id", "first_uuid", "second_uuid", "first_name", "second_name", "state",
            "created_at", "engaged_until", "married_at", "divorce_at", "bond_value",
            "total_bond_value", "together_seconds", "bond_level", "bond_level_name",
            "bond_next_value", "bond_progress_percent", "first_vowed", "second_vowed");
    private static final Set<String> GIFT_FIELDS = Set.of("id", "marriage_id", "from_name", "item", "created_at");
    private static final Set<String> DIVORCE_FIELDS = Set.of(
            "id", "marriage_id", "requester_name", "type", "reason", "first_name", "second_name",
            "state_before", "created_at", "effective_at");

    private final MarriageRepository repository;
    private final ObjectMapper json = new ObjectMapper();

    public MarriageImportService(MarriageRepository repository) {
        this.repository = repository;
    }

    public synchronized Map<String, Object> importSnapshot(String body) {
        if (body == null || body.length() > 64 * 1024 * 1024) {
            throw new MarriageException(400, "INVALID_IMPORT", "请求正文为空或超过 64 Mi 字符");
        }
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JsonProcessingException e) {
            throw new MarriageException(400, "INVALID_IMPORT", "JSON 无效");
        }
        if (root == null || !root.isObject()) throw new MarriageException(400, "INVALID_IMPORT", "请求必须是 JSON 对象");

        List<Map<String, Object>> marriages = rows(root.get("marriages"), MARRIAGE_FIELDS, "marriages");
        List<Map<String, Object>> gifts = rows(root.get("gifts"), GIFT_FIELDS, "gifts");
        List<Map<String, Object>> divorces = rows(root.get("divorces"), DIVORCE_FIELDS, "divorces");

        int written = write(MarriageRepository.MARRIAGES, marriages)
                + write(MarriageRepository.GIFTS, gifts)
                + write(MarriageRepository.DIVORCES, divorces);

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("id", MarriageRepository.META_ID);
        meta.put("importedAt", String.valueOf(Instant.now().getEpochSecond()));
        repository.save(MarriageRepository.META, MarriageRepository.META_ID, meta);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("marriages", marriages.size());
        result.put("gifts", gifts.size());
        result.put("divorces", divorces.size());
        result.put("written", written);
        result.put("retrySafe", true);
        return result;
    }

    private int write(String collection, List<Map<String, Object>> rows) {
        int written = 0;
        for (Map<String, Object> row : rows) {
            repository.save(collection, String.valueOf(row.get("id")), row);
            written++;
        }
        return written;
    }

    private List<Map<String, Object>> rows(JsonNode node, Set<String> allowed, String name) {
        if (node == null || node.isNull()) return List.of();
        if (!node.isArray() || node.size() > MAX_BATCH) {
            throw new MarriageException(400, "INVALID_IMPORT", name + " 必须是记录数组，且不超过 " + MAX_BATCH + " 条");
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (JsonNode record : node) {
            if (!record.isObject()) throw new MarriageException(400, "INVALID_IMPORT", name + " 含非对象记录");
            Map<String, Object> row = new LinkedHashMap<>();
            record.fields().forEachRemaining(entry -> {
                String field = entry.getKey();
                if (!allowed.contains(field)) {
                    throw new MarriageException(400, "INVALID_IMPORT", name + " 不允许的字段: " + field);
                }
                JsonNode value = entry.getValue();
                if (value == null || value.isNull()) return;
                if (!(value.isTextual() || value.isNumber() || value.isBoolean())) {
                    throw new MarriageException(400, "INVALID_IMPORT", name + " 字段 " + field + " 只接受标量");
                }
                row.put(field, value.isTextual() ? value.textValue() : value.numberValue());
            });
            Object id = row.get("id");
            if (id == null || !String.valueOf(id).matches("[0-9]{1,18}")) {
                throw new MarriageException(400, "INVALID_IMPORT", name + " 记录缺少合法 id");
            }
            row.put("id", String.valueOf(id));
            result.add(row);
        }
        return result;
    }
}
