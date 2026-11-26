package online.yudream.base.plugin.mcguild.domain.aggregate;

import java.util.Locale;

/**
 * 站点用户与 Minecraft UUID 的绑定申请。
 *
 * <p>本站没有游戏内回执通道，因此「这个 UUID 是你的」在本站只能靠
 * 「UUID + 快照里的玩家名同时命中」来验，属于弱验证；默认要求管理员审核
 * （{@code bindingApprovalRequired}），审核通过后才允许自助改 LOGO，
 * 避免有人绑定他人 UUID 直接改别人的公会图。</p>
 *
 * @param userId     宿主的系统用户 ID（字符串，来自可信 principal）
 * @param playerUuid 归一化后的 MC UUID
 * @param playerName 申请人填写的游戏内名字（与快照比对后展示）
 * @param status     PENDING / APPROVED / REJECTED
 * @param guildId    绑定时命中的公会（同 UUID 可能同时属于多个公会，这里只作展示）
 * @param requestedAt 申请时间
 * @param reviewedAt  审核时间
 * @param reviewedBy  审核人用户 ID，系统自动通过时为空
 */
public record GuildBinding(
        String userId,
        String playerUuid,
        String playerName,
        String status,
        String guildId,
        long requestedAt,
        long reviewedAt,
        String reviewedBy
) {

    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";

    public GuildBinding {
        userId = userId == null ? "" : userId.trim();
        playerUuid = GuildMember.normalizeUuid(playerUuid);
        playerName = playerName == null ? "" : playerName.trim();
        status = normalizeStatus(status);
        guildId = guildId == null ? "" : guildId.trim();
        if (requestedAt < 0) {
            requestedAt = 0;
        }
        if (reviewedAt < 0) {
            reviewedAt = 0;
        }
        reviewedBy = reviewedBy == null ? "" : reviewedBy.trim();
    }

    public static GuildBinding pending(String userId, String playerUuid, String playerName, String guildId, long now) {
        return new GuildBinding(userId, playerUuid, playerName, PENDING, guildId, now, 0, "");
    }

    public GuildBinding approved(long now, String reviewer) {
        return new GuildBinding(userId, playerUuid, playerName, APPROVED, guildId, requestedAt, now, reviewer);
    }

    public GuildBinding rejected(long now, String reviewer) {
        return new GuildBinding(userId, playerUuid, playerName, REJECTED, guildId, requestedAt, now, reviewer);
    }

    public boolean approvedBinding() {
        return APPROVED.equals(status);
    }

    public String statusLabel() {
        return switch (status) {
            case APPROVED -> "已通过";
            case REJECTED -> "已驳回";
            default -> "待审核";
        };
    }

    public static String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return PENDING;
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case APPROVED, REJECTED, PENDING -> normalized;
            default -> PENDING;
        };
    }
}
