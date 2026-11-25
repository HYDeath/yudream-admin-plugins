package online.yudream.base.plugin.polls.domain;

/** 投票类型：单选只能选一个选项，多选受 settings.vote.maxOptions 限制。 */
public enum PollType {
    SINGLE,
    MULTIPLE;

    public static PollType fromDoc(String raw) {
        if (raw == null) {
            return SINGLE;
        }
        return switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "multiple", "multi", "multi_select" -> MULTIPLE;
            default -> SINGLE;
        };
    }

    public String code() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
