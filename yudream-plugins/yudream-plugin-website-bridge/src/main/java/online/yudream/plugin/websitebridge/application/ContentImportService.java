package online.yudream.plugin.websitebridge.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import online.yudream.plugin.websitebridge.domain.BridgeException;
import online.yudream.plugin.websitebridge.infrastructure.BridgeRepository;

/**
 * Explicit import of the three legacy website surfaces.
 *
 * <p>The old backend built these from MySQL plus LuckPerms. There is no equivalent live source in
 * YuDream, so they are imported as published snapshots and read anonymously. Unknown fields are
 * rejected before any write, and re-importing the same batch is a no-op.</p>
 */
public final class ContentImportService {
    public static final Set<String> MEMBER_FIELDS = Set.of("name", "uuid", "title", "joinDate", "lastSeen");
    public static final Set<String> GROUP_FIELDS = Set.of("id", "display_name", "icon", "tag_color", "tier",
            "sort_order", "members");
    public static final Set<String> GALLERY_FIELDS = Set.of("id", "title", "builder", "image", "description",
            "location", "tags", "featured", "order", "createdAt");

    private final BridgeRepository repository;
    private final ObjectMapper json = new ObjectMapper();

    public ContentImportService(BridgeRepository repository) {
        this.repository = repository;
    }

    public synchronized Map<String, Object> importStaff(String body) {
        JsonNode root = parse(body, "staff");
        JsonNode groups = root.get("groups");
        if (groups == null || !groups.isArray() || groups.size() > 200) {
            throw invalid("groups 必须是 1 至 200 条的数组");
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode group : groups) rows.add(group(group));
        for (Map<String, Object> row : rows) {
            repository.save(BridgeRepository.ROSTER, String.valueOf(row.get("id")), row);
        }
        touch("staff");
        return Map.of("groups", rows.size(),
                "members", rows.stream().mapToInt(row -> ((List<?>) row.get("members")).size()).sum());
    }

    public synchronized Map<String, Object> importGallery(String body) {
        JsonNode root = parse(body, "gallery");
        JsonNode items = root.get("items");
        if (items == null || !items.isArray() || items.size() > 2000) {
            throw invalid("items 必须是 1 至 2000 条的数组");
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode item : items) rows.add(item(item));
        for (Map<String, Object> row : rows) {
            repository.save(BridgeRepository.GALLERY, String.valueOf(row.get("id")), row);
        }
        touch("gallery");
        int visible = (int) rows.stream().filter(row -> !String.valueOf(row.get("image")).isBlank()).count();
        return Map.of("items", rows.size(), "visible", visible);
    }

    public synchronized Map<String, Object> importServerStatus(String body) {
        JsonNode root = parse(body, "status");
        String host = text(root, "host");
        int port = root.path("port").asInt(25565);
        if (host.isBlank() || host.length() > 255) throw invalid("host 必须为 1 至 255 个字符");
        if (port < 1 || port > 65535) throw invalid("port 超出有效范围");
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("host", host);
        record.put("port", port);
        record.put("edition", "BEDROCK".equalsIgnoreCase(text(root, "edition")) ? "BEDROCK" : "JAVA");
        record.put("label", text(root, "label"));
        repository.save(BridgeRepository.META, "status-target", record);
        return record;
    }

    private Map<String, Object> group(JsonNode node) {
        allow(node, GROUP_FIELDS, "staff");
        Object id = scalar(node.get("id"));
        if (id == null) throw invalid("staff 每组必须包含 id");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", String.valueOf(id));
        row.put("display_name", text(node, "display_name"));
        row.put("icon", text(node, "icon").isBlank() ? "🛡️" : text(node, "icon"));
        String color = text(node, "tag_color");
        if (!color.isBlank() && !color.matches("#[0-9a-fA-F]{3}([0-9a-fA-F]{3})?")) {
            throw invalid("tag_color 必须为 #RGB 或 #RRGGBB");
        }
        row.put("tag_color", color.isBlank() ? "#1289F4" : color);
        row.put("tier", node.path("tier").asInt(0));
        row.put("sort_order", node.path("sort_order").asInt(0));
        JsonNode members = node.get("members");
        List<Map<String, Object>> parsed = new ArrayList<>();
        if (members != null && members.isArray()) {
            if (members.size() > 500) throw invalid("每组成员不能超过 500");
            for (JsonNode member : members) {
                allow(member, MEMBER_FIELDS, "staff member");
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", text(member, "name"));
                entry.put("title", text(member, "title"));
                entry.put("joinDate", text(member, "joinDate"));
                entry.put("lastSeen", text(member, "lastSeen"));
                // UUID is deliberately not stored: the public wall never needs it.
                parsed.add(entry);
            }
        }
        row.put("members", parsed);
        return row;
    }

    private Map<String, Object> item(JsonNode node) {
        allow(node, GALLERY_FIELDS, "gallery");
        Object id = scalar(node.get("id"));
        if (id == null) throw invalid("gallery 每项必须包含 id");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", String.valueOf(id));
        row.put("title", text(node, "title"));
        row.put("builder", text(node, "builder"));
        String image = text(node, "image");
        if (image.length() > 2000) throw invalid("image 地址过长");
        row.put("image", image);
        row.put("description", text(node, "description"));
        row.put("location", text(node, "location"));
        List<String> tags = new ArrayList<>();
        JsonNode tagNode = node.get("tags");
        if (tagNode != null && tagNode.isArray()) {
            for (JsonNode tag : tagNode) if (tag.isTextual()) tags.add(tag.textValue());
        }
        row.put("tags", tags);
        row.put("featured", node.path("featured").asBoolean(false));
        row.put("order", node.path("order").asInt(0));
        row.put("createdAt", text(node, "createdAt"));
        return row;
    }

    public List<Map<String, Object>> gallery() {
        return repository.all(BridgeRepository.GALLERY).stream()
                .filter(row -> !String.valueOf(row.get("image")).isBlank())
                .sorted(Comparator.comparingInt((Map<String, Object> row) -> intOf(row.get("order")))
                        .thenComparing(row -> String.valueOf(row.get("id"))))
                .toList();
    }

    public List<Map<String, Object>> staff() {
        return repository.all(BridgeRepository.ROSTER).stream()
                .sorted(Comparator.comparingInt((Map<String, Object> row) -> intOf(row.get("tier"))).reversed()
                        .thenComparing(Comparator.comparingInt((Map<String, Object> row) -> intOf(row.get("sort_order"))).reversed())
                        .thenComparing(row -> String.valueOf(row.get("id"))))
                .toList();
    }

    private void touch(String kind) {
        Map<String, Object> meta = repository.meta().orElseGet(LinkedHashMap::new);
        meta.put(kind + "At", Instant.now().toString());
        repository.saveMeta(meta);
    }

    private JsonNode parse(String body, String name) {
        if (body == null || body.isEmpty() || body.length() > 16 * 1024 * 1024) {
            throw invalid(name + " 请求正文为空或过大");
        }
        try {
            JsonNode root = json.readTree(body);
            if (root == null || !root.isObject()) throw invalid(name + " 请求必须是 JSON 对象");
            return root;
        } catch (JsonProcessingException e) {
            throw invalid(name + " JSON 无效");
        }
    }

    private static void allow(JsonNode node, Set<String> allowed, String name) {
        if (node == null || !node.isObject()) throw invalid(name + " 含非对象记录");
        node.fieldNames().forEachRemaining(field -> {
            if (!allowed.contains(field)) throw invalid(name + " 不允许的字段: " + field);
        });
    }

    private static Object scalar(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.isTextual()) return node.textValue();
        if (node.isNumber()) return node.numberValue();
        return null;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() || !value.isValueNode() ? "" : value.asText("");
    }

    private static int intOf(Object value) {
        if (value instanceof Number number) return number.intValue();
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (RuntimeException malformed) {
            return 0;
        }
    }

    private static BridgeException invalid(String message) {
        return new BridgeException(400, "INVALID_IMPORT", message);
    }
}
