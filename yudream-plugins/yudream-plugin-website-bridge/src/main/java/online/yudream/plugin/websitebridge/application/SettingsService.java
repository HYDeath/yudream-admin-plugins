package online.yudream.plugin.websitebridge.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * Plugin settings backed by {@code settings-schema.json}, so the admin page is rendered from the
 * declared fields instead of hard-coded form markup.
 */
public final class SettingsService {
    public static final String COLLECTION = "bridge-settings";
    public static final String DOC_ID = "global";

    private final PluginDocumentStore documents;
    private final ObjectMapper json = new ObjectMapper();
    private volatile Map<String, Object> cached;
    private volatile JsonNode schema;

    public SettingsService(PluginDocumentStore documents) {
        this.documents = documents;
    }

    public Map<String, Object> schema() {
        return json.convertValue(schemaNode(), Map.class);
    }

    public Map<String, Object> values() {
        Map<String, Object> stored = raw();
        Map<String, Object> result = new LinkedHashMap<>();
        fields().forEach((key, field) -> {
            Object value = stored.containsKey(key) ? stored.get(key) : defaultOf(field);
            if (value != null) result.put(key, value);
        });
        return result;
    }

    public String text(String key) {
        Object value = values().get(key);
        return value == null ? "" : String.valueOf(value);
    }

    public int integer(String key) {
        Object value = values().get(key);
        if (value instanceof Number number) return number.intValue();
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (RuntimeException malformed) {
            return 0;
        }
    }

    public synchronized Map<String, Object> update(Map<String, Object> patch) {
        Map<String, Map<String, Object>> declared = fields();
        Map<String, Object> stored = new LinkedHashMap<>(raw());
        for (Map.Entry<String, Object> entry : patch.entrySet()) {
            Map<String, Object> field = declared.get(entry.getKey());
            if (field == null) throw new online.yudream.plugin.websitebridge.domain.BridgeException(
                    400, "UNKNOWN_SETTING", "未声明的设置项：" + entry.getKey());
            stored.put(entry.getKey(), normalize(field, entry.getValue()));
        }
        documents.save(COLLECTION, DOC_ID, stored);
        cached = stored;
        return values();
    }

    private Object normalize(Map<String, Object> field, Object value) {
        String type = String.valueOf(field.getOrDefault("type", "text"));
        return switch (type) {
            case "switch" -> value instanceof Boolean bool ? bool : Boolean.parseBoolean(String.valueOf(value));
            case "number" -> {
                int number;
                try {
                    number = value instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(value).trim());
                } catch (RuntimeException malformed) {
                    throw new online.yudream.plugin.websitebridge.domain.BridgeException(
                            400, "INVALID_SETTING", "必须是整数");
                }
                int min = field.get("min") instanceof Number n ? n.intValue() : Integer.MIN_VALUE;
                int max = field.get("max") instanceof Number n ? n.intValue() : Integer.MAX_VALUE;
                if (number < min || number > max) {
                    throw new online.yudream.plugin.websitebridge.domain.BridgeException(
                            400, "INVALID_SETTING", "超出允许范围 " + min + " 到 " + max);
                }
                yield number;
            }
            case "tags" -> {
                List<String> items = new ArrayList<>();
                if (value instanceof List<?> list) {
                    for (Object item : list) if (item != null) items.add(String.valueOf(item).trim());
                }
                yield items;
            }
            default -> {
                String text = value == null ? "" : String.valueOf(value).trim();
                int limit = field.get("maxLength") instanceof Number n ? n.intValue() : 200;
                if (text.length() > limit) {
                    throw new online.yudream.plugin.websitebridge.domain.BridgeException(
                            400, "INVALID_SETTING", "长度不能超过 " + limit);
                }
                yield text;
            }
        };
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> raw() {
        if (cached != null) return cached;
        Map<String, Object> loaded = documents.findById(COLLECTION, DOC_ID)
                .map(row -> new LinkedHashMap<>(row))
                .orElseGet(LinkedHashMap::new);
        cached = loaded;
        return loaded;
    }

    private Map<String, Map<String, Object>> fields() {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        JsonNode sections = schemaNode().path("sections");
        if (sections.isArray()) {
            for (JsonNode section : sections) {
                for (JsonNode field : section.path("fields")) {
                    String key = field.path("key").asText("");
                    if (!key.isBlank()) result.put(key, json.convertValue(field, Map.class));
                }
            }
        }
        return result;
    }

    private JsonNode schemaNode() {
        JsonNode node = schema;
        if (node != null) return node;
        try (var stream = getClass().getResourceAsStream("/settings-schema.json")) {
            if (stream == null) throw new IllegalStateException("缺少 settings-schema.json");
            node = json.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            schema = node;
            return node;
        } catch (java.io.IOException e) {
            throw new IllegalStateException("读取设置 schema 失败：" + e.getMessage(), e);
        }
    }

    private static Object defaultOf(Map<String, Object> field) {
        Object value = field.get("default");
        if (value != null) return value;
        return switch (String.valueOf(field.getOrDefault("type", "text"))) {
            case "switch" -> true;
            case "number" -> 0;
            case "tags" -> new ArrayList<String>();
            default -> "";
        };
    }
}
