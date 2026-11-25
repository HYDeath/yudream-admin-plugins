package online.yudream.base.plugin.polls.domain;

/**
 * 投票状态。
 *
 * <p>DRAFT 不出现在公开列表；ACTIVE 按时间窗判断是否可投；
 * CLOSED 为管理员手动结束或到点自动结束后的终态，允许翻看结果。</p>
 */
public enum PollStatus {
    DRAFT,
    ACTIVE,
    CLOSED;

    public static PollStatus fromDoc(String raw) {
        if (raw == null) {
            return ACTIVE;
        }
        return switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "draft", "pending" -> DRAFT;
            case "closed", "finished", "completed", "ended", "disabled" -> CLOSED;
            default -> ACTIVE;
        };
    }

    public String code() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
