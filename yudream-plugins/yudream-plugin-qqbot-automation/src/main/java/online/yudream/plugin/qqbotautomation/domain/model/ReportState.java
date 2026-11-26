package online.yudream.plugin.qqbotautomation.domain.model;

/** 举报的确认与撤销不从普通聊天文本取得权限。 */
public enum ReportState {
    PENDING, CONFIRMED, DISMISSED, REVOKED;

    public ReportState review(String action) {
        ReportState next = switch (action) {
            case "CONFIRM" -> CONFIRMED;
            case "DISMISS" -> DISMISSED;
            case "REVOKE" -> REVOKED;
            default -> throw new IllegalArgumentException("不支持的举报处理动作");
        };
        if (next == this) return this;
        if (this == PENDING && (next == CONFIRMED || next == DISMISSED) || this == CONFIRMED && next == REVOKED) return next;
        throw new IllegalArgumentException("当前状态不能执行该动作，请刷新举报记录");
    }
}
