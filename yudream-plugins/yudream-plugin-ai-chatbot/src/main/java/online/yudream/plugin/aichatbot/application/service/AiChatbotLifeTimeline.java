package online.yudream.plugin.aichatbot.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotLifeState.Slot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 自然时段和具体区间均为左闭右开；具体区间优先，跨午夜只保留当天部分。 */
public final class AiChatbotLifeTimeline {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern RANGE = Pattern.compile("^(\\d{2}):(\\d{2})\\s*[-–~～至]\\s*(\\d{2}):(\\d{2})$");
    private static final Map<String, int[]> PERIODS = Map.of(
            "凌晨", new int[]{0, 360}, "早上", new int[]{360, 540}, "上午", new int[]{540, 720},
            "中午", new int[]{720, 840}, "下午", new int[]{840, 1080}, "傍晚", new int[]{1080, 1200},
            "晚上", new int[]{1200, 1380}, "深夜", new int[]{1380, 1440});

    private AiChatbotLifeTimeline() { }
    public record Parsed(String scheduleSummary, String styleSummary, List<Slot> timeline) { }

    public static Parsed parse(String content, String date) {
        if (content == null || content.length() > 40_000) throw new IllegalArgumentException("生活状态结果为空或过长");
        JsonNode root;
        try { root = JSON.readTree(content); }
        catch (Exception error) { throw new IllegalArgumentException("生活状态必须是有效的 JSON 对象", error); }
        if (root == null || !root.isObject() || !date.equals(text(root, "date", 10, true)))
            throw new IllegalArgumentException("生活状态日期与目标日期不一致");
        String schedule = text(root, "schedule_summary", 400, true), style = text(root, "style_summary", 400, true);
        JsonNode rows = root.get("timeline");
        if (rows == null || !rows.isArray() || rows.size() < 3 || rows.size() > 24)
            throw new IllegalArgumentException("生活时间线必须包含 3 到 24 个有效时段");
        var slots = new ArrayList<Slot>();
        for (JsonNode row : rows) {
            String time = text(row, "time", 40, true);
            int start, end;
            boolean explicit = !PERIODS.containsKey(time);
            if (!explicit) { start = PERIODS.get(time)[0]; end = PERIODS.get(time)[1]; }
            else {
                var match = RANGE.matcher(time);
                if (!match.matches()) throw new IllegalArgumentException("无法识别生活时间线时段");
                start = minute(match.group(1), match.group(2), false);
                end = minute(match.group(3), match.group(4), true);
                if (start == end) throw new IllegalArgumentException("生活时段起止时间不能相同");
                if (end < start) end = 1440;
            }
            slots.add(new Slot(time, start, end, explicit, text(row, "schedule", 300, true), text(row, "outfit", 200, true),
                    text(row, "mood", 100, false), text(row, "location", 100, false), text(row, "note", 200, false)));
        }
        slots.sort(Comparator.comparingInt(Slot::startMinute).thenComparingInt(Slot::endMinute));
        return new Parsed(schedule, style, List.copyOf(slots));
    }

    public static Slot current(List<Slot> timeline, int minute) {
        if (minute < 0 || minute >= 1440) throw new IllegalArgumentException("当天分钟数无效");
        return timeline.stream().filter(slot -> slot.startMinute() <= minute && minute < slot.endMinute())
                .min(Comparator.comparing(Slot::explicit).reversed()
                        .thenComparingInt(slot -> slot.endMinute() - slot.startMinute()))
                .orElseGet(() -> {
                    String outfit = timeline.stream().filter(slot -> slot.startMinute() <= minute)
                            .max(Comparator.comparingInt(Slot::startMinute)).map(Slot::outfit).orElse("");
                    return new Slot("当前空档", minute, minute + 1, false, "空闲", outfit, "", "", "");
                });
    }

    private static int minute(String hour, String minute, boolean end) {
        int h = Integer.parseInt(hour), m = Integer.parseInt(minute);
        if (m > 59 || h > 24 || (h == 24 && (!end || m != 0))) throw new IllegalArgumentException("生活时段时间无效");
        return h * 60 + m;
    }

    private static String text(JsonNode root, String field, int max, boolean required) {
        JsonNode node = root.get(field);
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            if (required) throw new IllegalArgumentException("生活状态缺少有效字段：" + field);
            return "";
        }
        String value = node.asText().strip();
        if (value.length() > max) throw new IllegalArgumentException("生活状态字段过长：" + field);
        return value;
    }
}
