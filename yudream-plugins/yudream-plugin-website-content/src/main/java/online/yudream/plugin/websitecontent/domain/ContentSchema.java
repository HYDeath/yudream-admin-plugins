package online.yudream.plugin.websitecontent.domain;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Legacy field names, bounded scalars and inert Markdown text; no rendering or executable configuration. */
public final class ContentSchema {
    private static final Set<String> FLAGS = Set.of("is_pinned", "is_auto", "notify_game");
    private static final Set<String> INTEGERS = Set.of("sort_order", "notify_seq");
    private static final Set<String> DATES = Set.of("date", "log_date", "achieved_date", "created_at");
    private static final Map<String, Integer> TEXT_LIMITS = Map.ofEntries(
            Map.entry("title", 255), Map.entry("type", 50), Map.entry("content", 65535),
            Map.entry("version", 50), Map.entry("summary", 65535), Map.entry("items_json", 65535),
            Map.entry("tag_color", 20), Map.entry("category", 50), Map.entry("value", 100),
            Map.entry("icon", 50), Map.entry("description", 65535), Map.entry("status", 20));
    private final ObjectMapper json = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(8)
                    .maxStringLength(65535).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public record ImportBatch(ContentKind kind, List<Map<String, Object>> records) {}

    public ImportBatch parseImport(String body) {
        if (body == null || body.length() > 16 * 1024 * 1024) throw invalid("请求正文为空或超过 16 Mi 字符");
        JsonNode root = readJson(body);
        objectKeys(root, Set.of("kind", "records", "publish"));
        if (!root.path("kind").isTextual()) throw invalid("kind 必须是字符串");
        ContentKind kind = ContentKind.parse(root.get("kind").textValue());
        if (!root.path("publish").isBoolean() || !root.get("publish").booleanValue()) {
            throw invalid("必须显式设置 publish:true；导入即公开发布全部记录");
        }
        JsonNode records = root.path("records");
        if (!records.isArray() || records.isEmpty() || records.size() > 200) {
            throw invalid("records 必须为包含 1 至 200 条记录的数组");
        }
        List<Map<String, Object>> normalized = new ArrayList<>();
        for (JsonNode record : records) normalized.add(normalize(kind, record));
        return new ImportBatch(kind, List.copyOf(normalized));
    }

    public Map<String, Object> normalize(ContentKind kind, JsonNode record) {
        objectKeys(record, kind.fields());
        if (!record.hasNonNull("id") || !record.hasNonNull("title")) throw invalid("每条记录必须包含 id 和 title");
        if (kind == ContentKind.CHANGELOGS && !record.hasNonNull("version")) throw invalid("更新日志必须包含 version");
        Map<String, Object> result = new LinkedHashMap<>();
        record.fields().forEachRemaining(entry -> {
            String field = entry.getKey();
            JsonNode value = entry.getValue();
            if (field.equals("id")) {
                result.put(field, id(value));
            } else if (value.isNull()) {
                result.put(field, null);
            } else if (FLAGS.contains(field)) {
                if (value.isBoolean()) result.put(field, value.booleanValue() ? 1 : 0);
                else if (value.isIntegralNumber() && value.canConvertToInt() && (value.intValue() == 0 || value.intValue() == 1)) {
                    result.put(field, value.intValue());
                } else throw invalid(field + " 必须为 boolean 或整数 0/1");
            } else if (INTEGERS.contains(field)) {
                if (!value.isIntegralNumber() || !value.canConvertToInt() || (field.equals("notify_seq") && value.intValue() < 0)) {
                    throw invalid(field + " 必须为 int32，notify_seq 不可为负");
                }
                result.put(field, value.intValue());
            } else {
                int limit = DATES.contains(field) ? 64 : TEXT_LIMITS.get(field);
                if (!value.isTextual() || value.textValue().length() > limit || value.textValue().indexOf('\0') >= 0) {
                    throw invalid(field + " 必须为不含 NUL、长度不超过 " + limit + " 的字符串");
                }
                String text = value.textValue();
                if ((field.equals("title") || field.equals("version")) && text.isBlank()) throw invalid(field + " 不能为空");
                if (DATES.contains(field)) validateDate(text);
                if (field.equals("status") && !Set.of("planned", "doing", "done").contains(text)) throw invalid("status 仅支持 planned/doing/done");
                if (field.equals("tag_color") && !text.matches("#[0-9a-fA-F]{3}([0-9a-fA-F]{3})?")) {
                    throw invalid("tag_color 必须为 #RGB 或 #RRGGBB");
                }
                if (field.equals("items_json")) validateItems(text);
                // Deliberately do not trim, sanitize, render or execute Markdown/embedded HTML.
                // Public clients must use a safe Markdown renderer and sanitize the rendered HTML.
                result.put(field, text);
            }
        });
        return result;
    }

    public String id(JsonNode value) {
        if (!value.isTextual() && !value.isIntegralNumber()) throw invalid("id 必须为字符串或整数");
        String id = value.isTextual() ? value.textValue() : value.bigIntegerValue().toString();
        return validateId(id);
    }

    public static String validateId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) {
            throw invalid("id 必须为 1 至 128 个字母、数字、下划线或连字符，且以字母或数字开头");
        }
        if (Set.of("__proto__", "prototype", "constructor").contains(id)) throw invalid("id 不可为保留键");
        return id;
    }

    /** Compare canonical scalar values, ignoring host metadata but retaining all declared internal fields. */
    public boolean equivalent(ContentKind kind, Map<String, Object> stored, Map<String, Object> incoming) {
        try {
            Map<String, Object> storedFields = new LinkedHashMap<>();
            for (String field : kind.fields()) {
                if (stored.containsKey(field)) storedFields.put(field, stored.get(field));
            }
            // Unlike a response projection, comparison must not hide malformed declared values.
            Map<String, Object> previous = normalize(kind, json.valueToTree(storedFields));
            if (!previous.keySet().equals(incoming.keySet())) return false;
            for (String key : previous.keySet()) {
                Object left = previous.get(key);
                Object right = incoming.get(key);
                if (key.equals("items_json") && left instanceof String a && right instanceof String b) {
                    if (!readJson(a).equals(readJson(b))) return false;
                } else if (!java.util.Objects.equals(left, right)) return false;
            }
            return true;
        } catch (ContentException malformedStoredRecord) {
            return false;
        }
    }

    private void validateItems(String text) {
        JsonNode items = readJson(text);
        if (!items.isArray() || items.size() > 500) throw invalid("items_json 必须是最多 500 项的 JSON 数组字符串");
        for (JsonNode item : items) {
            objectKeys(item, Set.of("type", "text"));
            for (String field : List.of("type", "text")) {
                JsonNode value = item.path(field);
                int limit = field.equals("type") ? 50 : 10000;
                if (!value.isTextual() || value.textValue().length() > limit || value.textValue().indexOf('\0') >= 0) {
                    throw invalid("items_json 条目必须包含字符串 type(≤50) 和 text(≤10000)");
                }
            }
        }
    }

    private JsonNode readJson(String text) {
        try {
            JsonNode result = json.readTree(text);
            if (result == null) throw invalid("JSON 不可为空");
            return result;
        } catch (JsonProcessingException e) {
            throw invalid("JSON 无效、存在重复键或超出结构限制");
        }
    }

    private static void objectKeys(JsonNode node, Set<String> allowed) {
        if (!node.isObject()) throw invalid("记录或请求必须是 JSON 对象");
        for (Iterator<String> keys = node.fieldNames(); keys.hasNext();) {
            String key = keys.next();
            // An allowlist also excludes storage metadata, published, prototype and executable/config keys.
            if (!allowed.contains(key)) throw invalid("不允许的字段: " + key.substring(0, Math.min(key.length(), 64)));
        }
    }

    private static void validateDate(String text) {
        try {
            if (text.length() == 10) LocalDate.parse(text);
            else if (text.endsWith("Z") || text.matches(".*[+-][0-9]{2}:[0-9]{2}$")) OffsetDateTime.parse(text);
            else LocalDateTime.parse(text.replace(' ', 'T'));
        } catch (DateTimeParseException e) {
            throw invalid("日期必须为有效 ISO 日期/时间或 SQL datetime 字符串");
        }
    }

    public static ContentException invalid(String message) {
        return new ContentException(400, "INVALID_IMPORT", message);
    }
}
