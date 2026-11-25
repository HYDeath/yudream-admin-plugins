package online.yudream.base.plugin.polls.domain;

/** 玩家提出的投票申请状态。 */
public enum ProposalStatus {
    PENDING,
    APPROVED,
    REJECTED;

    public static ProposalStatus fromDoc(String raw) {
        if (raw == null) {
            return PENDING;
        }
        return switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "approved", "accepted" -> APPROVED;
            case "rejected", "denied" -> REJECTED;
            default -> PENDING;
        };
    }

    public String code() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
