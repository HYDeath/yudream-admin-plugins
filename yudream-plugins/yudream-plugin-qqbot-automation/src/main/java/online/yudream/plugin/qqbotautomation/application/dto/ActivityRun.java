package online.yudream.plugin.qqbotautomation.application.dto;

import java.util.List;

public record ActivityRun(String id, String groupKey, String connectionId, String channelId, String trigger,
                          String scheduledDate, String pushTime, String timeZone, String status, int attempts,
                          long createdAt, long updatedAt, long nextRetryAt, int inactiveCount,
                          String error, List<String> messageIds) {
    public ActivityRun state(String nextStatus, long now, long retryAt, int count, String detail, List<String> ids) {
        return new ActivityRun(id, groupKey, connectionId, channelId, trigger, scheduledDate, pushTime, timeZone,
                nextStatus, attempts, createdAt, now, retryAt, count, detail, ids);
    }
}
