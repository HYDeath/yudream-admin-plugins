package online.yudream.plugin.qqbotautomation.application.dto;

public record ActivityGroupState(String id, String connectionId, String channelId, long syncedAt,
                                 long nextSyncAt, String syncError, String rosterWarning) {
    public ActivityGroupState(String id, String connectionId, String channelId, long syncedAt,
                              long nextSyncAt, String syncError) {
        this(id, connectionId, channelId, syncedAt, nextSyncAt, syncError, "");
    }
}
