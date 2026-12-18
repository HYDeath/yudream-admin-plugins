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
}
