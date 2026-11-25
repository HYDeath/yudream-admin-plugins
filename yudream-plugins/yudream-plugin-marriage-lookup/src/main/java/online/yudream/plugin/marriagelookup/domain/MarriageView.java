package online.yudream.plugin.marriagelookup.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Legacy game-plugin row projection.
 *
 * <p>The published gameside tables store Unix seconds and numeric counters as strings in
 * MongoDB, so every number is parsed defensively and re-emitted under the field names the
 * old website already consumes. No UUID is exposed: the public view only carries names.</p>
 */
public final class MarriageView {
    public static final Set<String> STATES = Set.of("ENGAGED", "PREPARING", "CEREMONY", "MARRIED", "DIVORCE_PENDING");
    private static final String[] LEVEL_REQUIREMENTS = {"0", "100", "250", "500", "900", "1400", "2100", "3000", "4200", "5600", "7200"};

    private static final Map<String, String> STATE_NAMES = Map.of(
            "ENGAGED", "已订盟/求婚待应允",
            "PREPARING", "备礼中",
            "CEREMONY", "婚仪进行中",
            "MARRIED", "已合卺",
            "DIVORCE_PENDING", "和离冷静期");

    private static final Map<String, String> DIVORCE_NAMES = Map.of(
            "HELI", "和离/休书",
            "ADMIN_BREAK", "管理员撤销");

    private MarriageView() {}

    public static Map<String, Object> row(Map<String, Object> source) {
        String firstName = text(source.get("first_name"), "未知玩家");
        String secondName = text(source.get("second_name"), "未知玩家");
        long marriedAt = integer(source.get("married_at"));
        long now = Instant.now().getEpochSecond();
        int level = level(source);
        String levelName = text(source.get("bond_level_name"), "羁绊");
        int bondValue = (int) integer(source.get("bond_value"));
        int bondNext = (int) integer(source.get("bond_next_value"));
        int progress = progress(source, bondValue, bondNext);

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", String.valueOf(source.get("id")));
        view.put("firstName", firstName);
        view.put("secondName", secondName);
        view.put("state", text(source.get("state"), ""));
        view.put("stateText", STATE_NAMES.getOrDefault(text(source.get("state"), ""), text(source.get("state"), "")));
        view.put("createdAt", iso(source.get("created_at")));
        view.put("marriedAt", iso(source.get("married_at")));
        view.put("divorceAt", iso(source.get("divorce_at")));
        view.put("bondValue", bondValue);
        view.put("totalBondValue", (int) integer(source.get("total_bond_value")));
        view.put("bondLevel", level);
        view.put("bondLevelName", levelName);
        view.put("bondNextValue", bondNext);
        view.put("bondProgressPercent", progress);
        view.put("levelText", levelName + " Lv." + level);
        // Emitted as int on purpose: the host serializes Long as a JSON string for long-ID safety.
        view.put("togetherSeconds", clamp(integer(source.get("together_seconds"))));
        view.put("marriedDays", clamp(marriedAt > 0 ? Math.max(0, (now - marriedAt) / 86400) : 0));
        view.put("level", level);
        view.put("marriedDurationScore", clamp(marriedAt > 0 ? Math.max(0, now - marriedAt) : 0));
        view.put("firstVowed", flag(source.get("first_vowed")));
        view.put("secondVowed", flag(source.get("second_vowed")));
        return view;
    }

    public static Map<String, Object> gift(Map<String, Object> source) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("fromName", text(source.get("from_name"), "神秘玩家"));
        view.put("item", text(source.get("item"), "神秘贺礼"));
        view.put("createdAt", iso(source.get("created_at")));
        return view;
    }

    public static Map<String, Object> divorce(Map<String, Object> source) {
        String type = text(source.get("type"), "");
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", String.valueOf(source.get("id")));
        view.put("marriageId", String.valueOf(source.get("marriage_id")));
        view.put("requesterName", text(source.get("requester_name"), "未知玩家"));
        view.put("type", type);
        view.put("typeText", DIVORCE_NAMES.getOrDefault(type, type));
        view.put("reason", text(source.get("reason"), ""));
        view.put("firstName", text(source.get("first_name"), "未知玩家"));
        view.put("secondName", text(source.get("second_name"), "未知玩家"));
        view.put("stateBefore", text(source.get("state_before"), ""));
        view.put("createdAt", iso(source.get("created_at")));
        view.put("effectiveAt", iso(source.get("effective_at")));
        return view;
    }

    /** Public overview counters computed from the published rows, never from raw storage sizes. */
    public static Map<String, Object> overview(List<Map<String, Object>> rows) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            counts.merge(text(row.get("state"), ""), 1, Integer::sum);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("totalCount", rows.size());
        data.put("marriedCount", counts.getOrDefault("MARRIED", 0));
        data.put("engagedCount", counts.getOrDefault("ENGAGED", 0));
        data.put("preparingCount", counts.getOrDefault("PREPARING", 0));
        data.put("ceremonyCount", counts.getOrDefault("CEREMONY", 0));
        data.put("divorcePendingCount", counts.getOrDefault("DIVORCE_PENDING", 0));
        return data;
    }

    private static int level(Map<String, Object> source) {
        long stored = integer(source.get("bond_level"));
        if (stored > 0) return (int) Math.min(stored, LEVEL_REQUIREMENTS.length);
        long total = Math.max(integer(source.get("total_bond_value")), integer(source.get("bond_value")));
        int level = 1;
        for (int index = 0; index < LEVEL_REQUIREMENTS.length; index++) {
            if (total >= Long.parseLong(LEVEL_REQUIREMENTS[index])) level = index + 1;
        }
        return Math.min(level, LEVEL_REQUIREMENTS.length);
    }

    private static int progress(Map<String, Object> source, int bondValue, int bondNext) {
        Object stored = source.get("bond_progress_percent");
        if (stored != null && !String.valueOf(stored).isBlank()) {
            return (int) Math.max(0, Math.min(100, integer(stored)));
        }
        if (bondNext <= 0) return 0;
        return Math.max(0, Math.min(100, (int) Math.round(bondValue * 100.0 / bondNext)));
    }

    private static int clamp(long value) {
        return (int) Math.max(0, Math.min(Integer.MAX_VALUE, value));
    }

    private static boolean flag(Object value) {
        if (value instanceof Boolean bool) return bool;
        return integer(value) != 0;
    }

    static String text(Object value, String fallback) {
        if (value == null) return fallback;
        String text = String.valueOf(value);
        return text.isBlank() ? fallback : text;
    }

    /** BSON may deliver Int32, Int64 or string-encoded numbers from the game plugin. */
    static long integer(Object value) {
        if (value == null) return 0;
        if (value instanceof Number number) return number.longValue();
        if (value instanceof Boolean bool) return bool ? 1 : 0;
        try {
            return new BigDecimal(String.valueOf(value).trim()).longValue();
        } catch (RuntimeException malformed) {
            return 0;
        }
    }

    private static String iso(Object seconds) {
        long value = integer(seconds);
        return value > 0 ? Instant.ofEpochSecond(value).toString() : null;
    }
}
