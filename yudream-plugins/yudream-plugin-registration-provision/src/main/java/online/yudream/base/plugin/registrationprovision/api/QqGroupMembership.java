package online.yudream.base.plugin.registrationprovision.api;

/**
 * 官网账号当前是否在已配置的 QQ 群内（由 qqrobot 实现：10 分钟内在群里发过官网验证码，或实时查询到的群成员名册）。
 * 重新开通已停用的游戏登录前调用；UNKNOWN 表示此刻无法确认，调用方应拒绝并提示稍后重试。
 */
public interface QqGroupMembership {
    enum Status { IN_GROUP, NOT_IN_GROUP, UNKNOWN }

    Status status(String owner);

    enum Link { LINKED, NOT_LINKED, UNKNOWN }

    /** 官网账号是否已关联一个在群内的 QQ 群成员身份；旧版 qqrobot 不支持时为 UNKNOWN。 */
    default Link link(String owner) {
        return Link.UNKNOWN;
    }

    /** 后台是否要求「本人在 QQ 群内才能进服」。旧版 qqrobot 不支持时为 false。 */
    default boolean entryRequired() {
        return false;
    }

    /** 该官网账号在 QQ 侧的绑定记录（规范 UUID 或 {@code name:小写角色名} → 角色名），与官网角色合并计入名额。 */
    default java.util.Map<String, String> boundRoles(String owner) {
        return java.util.Map.of();
    }

    /**
     * 开启上述要求后，该账号的主号与小号此刻不能进服的原因（给玩家看）；可以进服时为空。
     * account 为 null 表示这个游戏档案不是任何官网账号的角色。
     */
    default java.util.Optional<String> entryRefusal(WebsiteAccounts.Account account) {
        return java.util.Optional.empty();
    }
}
