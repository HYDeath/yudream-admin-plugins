package online.yudream.plugin.websitecontent.domain;

import java.math.BigInteger;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public enum ContentKind {
    NEWS("news", "news", Set.of("id", "title", "type", "content", "date", "tag_color", "is_pinned"),
            new String[]{"is_pinned", "date", "id"}),
    CHANGELOGS("changelogs", "changelogs", Set.of("id", "version", "title", "summary", "items_json",
            "tag_color", "is_pinned", "log_date", "created_at", "sort_order", "notify_game", "notify_seq"),
            new String[]{"sort_order", "is_pinned", "log_date", "id"}),
    MILESTONES("milestones", "milestones", Set.of("id", "category", "title", "value", "icon", "description",
            "achieved_date", "sort_order", "is_auto", "created_at"),
            new String[]{"sort_order", "achieved_date", "id"}),
    TODO_LOGS("todo-logs", "todo_logs", Set.of("id", "title", "description", "status", "tag_color",
            "sort_order", "created_at"), new String[]{"sort_order", "id"});

    private static final Set<String> INTERNAL = Set.of("notify_game", "notify_seq");
    private final String code;
    private final String collection;
    private final Set<String> fields;
    private final String[] order;

    ContentKind(String code, String collection, Set<String> fields, String[] order) {
        this.code = code;
        this.collection = collection;
        this.fields = fields;
        this.order = order;
    }

    public String code() { return code; }
    public String collection() { return collection; }
    public Set<String> fields() { return fields; }

    public static ContentKind parse(String code) {
        for (ContentKind kind : values()) {
            if (kind.code.equals(code)) return kind;
        }
        throw new ContentException(400, "INVALID_KIND", "kind 仅支持 news、changelogs、milestones、todo-logs");
    }

    /** Positive allowlist projection, including for pre-existing or host-enriched documents. */
    public Map<String, Object> project(Map<String, Object> document, boolean publicView) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String field : fields) {
            if ((!publicView || !INTERNAL.contains(field)) && document.containsKey(field)) {
                Object value = document.get(field);
                // All content fields are scalar. Never reflect an unexpected nested stored value.
                if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean) {
                    result.put(field, field.equals("id") && value != null ? value.toString() : value);
                }
            }
        }
        return result;
    }

    public Comparator<Map<String, Object>> publicOrder() {
        return (left, right) -> {
            for (String field : order) {
                int compared = compare(left.get(field), right.get(field), field);
                if (compared != 0) return -compared;
            }
            return 0;
        };
    }

    private static int compare(Object left, Object right, String field) {
        if (left == right) return 0;
        if (left == null) return -1;
        if (right == null) return 1;
        if (field.equals("sort_order") || field.equals("is_pinned")) {
            return Long.compare(asLong(left), asLong(right));
        }
        String a = left.toString();
        String b = right.toString();
        if (field.equals("id") && a.matches("[0-9]+") && b.matches("[0-9]+")) {
            int numeric = new BigInteger(a).compareTo(new BigInteger(b));
            if (numeric != 0) return numeric;
        }
        return a.compareTo(b);
    }

    private static long asLong(Object value) {
        if (value instanceof Boolean flag) return flag ? 1 : 0;
        return value instanceof Number number ? number.longValue() : 0;
    }
}
