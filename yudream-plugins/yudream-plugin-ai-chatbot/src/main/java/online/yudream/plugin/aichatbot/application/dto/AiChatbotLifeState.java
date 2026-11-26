package online.yudream.plugin.aichatbot.application.dto;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;

/** 机器人虚构生活背景；与群知识、用户画像和真实日历分开存储。 */
public final class AiChatbotLifeState {
    private AiChatbotLifeState() { }

    public record Settings(String connectionId, String channelId, boolean enabled, String timezone,
                           int historyReferenceDays, String extraRequirements, AiChatbotModelPolicy models) {
        public Settings {
            connectionId = clean(connectionId);
            channelId = clean(channelId);
            timezone = timezone == null || timezone.isBlank() ? "Asia/Shanghai" : timezone.trim();
            extraRequirements = clean(extraRequirements);
            models = models == null ? AiChatbotModelPolicy.defaults() : models;
        }
        public static Settings defaults(String connectionId, String channelId) {
            return new Settings(connectionId, channelId, false, "Asia/Shanghai", 3, "", null);
        }
        public void validate() {
            requireScope(connectionId, channelId);
            try { ZoneId.of(timezone); }
            catch (DateTimeException error) { throw new IllegalArgumentException("请选择有效的 IANA 时区", error); }
            if (historyReferenceDays < 0 || historyReferenceDays > 7) throw new IllegalArgumentException("历史参考天数必须在 0 到 7 之间");
            if (extraRequirements.length() > 1000) throw new IllegalArgumentException("生活背景要求最多 1000 字符");
            models.validate();
        }
    }

    public record Slot(String time, int startMinute, int endMinute, boolean explicit,
                       String schedule, String outfit, String mood, String location, String note) { }

    public record Day(String id, String groupKey, String scopeKey, String date, String timezone,
                      String scheduleSummary, String styleSummary, List<Slot> timeline, long generatedAt) {
        public Day { timeline = timeline == null ? List.of() : List.copyOf(timeline); }
    }

    public record Status(boolean enabled, boolean running, String phase, String date, String timezone,
                         String currentTime, int automaticAttempts, int maxAutomaticAttempts,
                         long nextAttemptAt, String error, Day state, Slot current) { }

    public static void requireScope(String connectionId, String channelId) {
        if (connectionId == null || connectionId.isBlank() || connectionId.length() > 200
                || channelId == null || channelId.isBlank() || channelId.length() > 200)
            throw new IllegalArgumentException("请选择机器人连接和群聊");
    }

    private static String clean(String text) { return text == null ? "" : text.strip(); }
}
