package online.yudream.base.plugin.mcguild.domain.valobj;

/**
 * 一次数据同步的结果状态，用于后台展示「最后一次同步」。
 *
 * @param lastSyncedAt 最后成功时间（毫秒）
 * @param guildCount   公会数
 * @param memberCount  成员数
 * @param source       数据来源：manual（后台/接口推送）、url（定时拉取）、upload（文件上传）
 * @param ok           最近一次是否成功
 * @param message      最近一次的结果说明（成功/失败原因）
 */
public record SyncState(
        long lastSyncedAt,
        int guildCount,
        int memberCount,
        String source,
        boolean ok,
        String message
) {

    public SyncState {
        source = source == null ? "" : source.trim();
        message = message == null ? "" : message.trim();
        if (lastSyncedAt < 0) {
            lastSyncedAt = 0;
        }
        if (guildCount < 0) {
            guildCount = 0;
        }
        if (memberCount < 0) {
            memberCount = 0;
        }
    }

    public static SyncState empty() {
        return new SyncState(0, 0, 0, "", true, "");
    }
}
