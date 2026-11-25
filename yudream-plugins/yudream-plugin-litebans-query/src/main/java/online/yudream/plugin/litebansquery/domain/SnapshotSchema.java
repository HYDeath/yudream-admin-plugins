package online.yudream.plugin.litebansquery.domain;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict import boundary for a public API snapshot; no runtime LiteBans client is used. */
public final class SnapshotSchema {
    public static final String SOURCE = "legacy-public-api";
    private static final Set<String> HISTORY_FIELDS = Set.of(
            "id", "type", "uuid", "playerName", "staffName", "staffUuid", "reason", "time", "until",
            "active", "removedByName", "removedByUuid", "removedByDate", "removedReason", "server", "evidenceCount");
    private static final Set<String> EVIDENCE_FIELDS = Set.of("caseType", "caseId", "id", "description", "images", "createdAt");
    private static final Set<String> TYPES = Set.of("ban", "mute", "warn", "kick");
    private final ObjectMapper json = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(16)
                    .maxStringLength(65535).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public record ImportBatch(long snapshotAt, String source, List<Map<String, Object>> records) {}

    public ImportBatch parseHistoryImport(String body) {
        JsonNode root = readRoot(body);
        objectKeys(root, Set.of("records", "snapshotAt", "source"));
        return new ImportBatch(snapshotAt(root), source(root), parseRecords(root, false));
    }

    public ImportBatch parseEvidenceImport(String body) {
        JsonNode root = readRoot(body);
        objectKeys(root, Set.of("records", "snapshotAt", "source"));
        return new ImportBatch(snapshotAt(root), source(root), parseRecords(root, true));
    }

    private List<Map<String, Object>> parseRecords(JsonNode root, boolean evidence) {
        JsonNode records = root.get("records");
        if (records == null || !records.isArray() || records.isEmpty() || records.size() > 200) {
            throw SnapshotException.invalid("records 必须为包含 1 至 200 条记录的数组");
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (JsonNode record : records) result.add(evidence ? normalizeEvidence(record) : normalizeHistory(record));
        return List.copyOf(result);
    }

    private Map<String, Object> normalizeHistory(JsonNode record) {
        objectKeys(record, HISTORY_FIELDS);
        require(record, "id", "type", "time", "active");
        Map<String, Object> result = new LinkedHashMap<>();
        for (Iterator<Map.Entry<String, JsonNode>> it = record.fields(); it.hasNext();) {
            Map.Entry<String, JsonNode> entry = it.next();
            String field = entry.getKey();
            JsonNode value = entry.getValue();
            switch (field) {
                case "id" -> result.put(field, id(value, "id"));
                case "type" -> {
                    String type = text(value, field, 16);
                    if (!TYPES.contains(type)) throw SnapshotException.invalid("type 仅支持 ban/mute/warn/kick");
                    result.put(field, type);
                }
                case "time", "removedByDate" -> result.put(field, nonNegativeLong(value, field));
                case "until" -> {
                    long until = integralLong(value, field);
                    if (until < -1) throw SnapshotException.invalid(field + " 必须为 -1 或非负毫秒时间");
                    result.put(field, until);
                }
                case "evidenceCount" -> result.put(field, nonNegativeLong(value, field));
                case "active" -> {
                    if (!value.isBoolean()) throw SnapshotException.invalid("active 必须为 boolean");
                    result.put(field, value.booleanValue());
                }
                default -> result.put(field, nullableText(value, field, 65535));
            }
        }
        return result;
    }

    private Map<String, Object> normalizeEvidence(JsonNode record) {
        objectKeys(record, EVIDENCE_FIELDS);
        require(record, "caseType", "caseId", "id", "description", "images", "createdAt");
        String type = text(record.get("caseType"), "caseType", 16);
        if (!TYPES.contains(type)) throw SnapshotException.invalid("caseType 仅支持 ban/mute/warn/kick");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("caseType", type);
        result.put("caseId", id(record.get("caseId"), "caseId"));
        result.put("id", id(record.get("id"), "id"));
        result.put("description", text(record.get("description"), "description", 65535));
        JsonNode images = record.get("images");
        if (!images.isArray() || images.size() > 10) throw SnapshotException.invalid("images 必须是最多 10 个 URL 的数组");
        List<String> urls = new ArrayList<>();
        for (JsonNode image : images) {
            String url = text(image, "images", 2048);
            validateImageUrl(url);
            urls.add(url);
        }
        result.put("images", List.copyOf(urls));
        result.put("createdAt", nonNegativeLong(record.get("createdAt"), "createdAt"));
        return result;
    }

    private JsonNode readRoot(String body) {
        if (body == null || body.length() > 16 * 1024 * 1024) throw SnapshotException.invalid("请求正文为空或超过 16 Mi 字符");
        try {
            JsonNode root = json.readTree(body);
            if (root == null) throw SnapshotException.invalid("JSON 不可为空");
            return root;
        } catch (JsonProcessingException e) {
            throw SnapshotException.invalid("JSON 无效、存在重复键或超出结构限制");
        }
    }

    private static void objectKeys(JsonNode node, Set<String> allowed) {
        if (node == null || !node.isObject()) throw SnapshotException.invalid("请求或记录必须是 JSON 对象");
        for (Iterator<String> keys = node.fieldNames(); keys.hasNext();) {
            String key = keys.next();
            if (!allowed.contains(key)) throw SnapshotException.invalid("不允许的字段: " + key);
        }
    }

    private static void require(JsonNode record, String... fields) {
        for (String field : fields) {
            if (!record.hasNonNull(field)) throw SnapshotException.invalid("记录必须包含 " + field);
        }
    }

    private static long snapshotAt(JsonNode root) {
        return nonNegativeLong(root.get("snapshotAt"), "snapshotAt");
    }

    private static String source(JsonNode root) {
        String source = text(root.get("source"), "source", 64);
        if (!SOURCE.equals(source)) throw SnapshotException.invalid("source 必须显式为 legacy-public-api");
        return source;
    }

    private static String id(JsonNode value, String field) {
        String id = text(value, field, 128);
        if (id.isBlank() || id.codePoints().anyMatch(Character::isISOControl)) {
            throw SnapshotException.invalid(field + " 必须为非空字符串");
        }
        return id;
    }

    private static String nullableText(JsonNode value, String field, int max) {
        if (value.isNull()) return null;
        return text(value, field, max);
    }

    private static String text(JsonNode value, String field, int max) {
        if (value == null || !value.isTextual() || value.textValue().length() > max
                || value.textValue().indexOf('\0') >= 0) {
            throw SnapshotException.invalid(field + " 必须为不含 NUL、长度不超过 " + max + " 的字符串");
        }
        return value.textValue();
    }

    private static long nonNegativeLong(JsonNode value, String field) {
        long number = integralLong(value, field);
        if (number < 0) throw SnapshotException.invalid(field + " 必须为非负 long");
        return number;
    }

    private static long integralLong(JsonNode value, String field) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw SnapshotException.invalid(field + " 必须为 long");
        }
        return value.longValue();
    }

    private static void validateImageUrl(String value) {
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null || uri.getUserInfo() != null
                    || value.toLowerCase(java.util.Locale.ROOT).contains("javascript:")) {
                throw SnapshotException.invalid("images 只允许无凭据的 http/https URL");
            }
        } catch (URISyntaxException e) {
            throw SnapshotException.invalid("images 包含无效 URL");
        }
    }

    public static String key(String type, String id) {
        return type + ":" + id;
    }

    public static String evidenceKey(String type, String caseId, String id) {
        return type + ":" + caseId + ":" + id;
    }

    public static Set<String> types() { return new HashSet<>(TYPES); }
}
