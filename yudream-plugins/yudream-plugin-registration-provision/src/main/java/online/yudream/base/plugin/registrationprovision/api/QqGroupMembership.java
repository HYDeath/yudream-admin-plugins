package online.yudream.base.plugin.registrationprovision.api;

/**
 * 官网账号当前是否在已配置的 QQ 群内（由 qqrobot 实时查询群成员列表实现，不读缓存）。
 * 重新开通已停用的游戏登录前调用；UNKNOWN 表示此刻无法确认，调用方应拒绝并提示稍后重试。
 */
public interface QqGroupMembership {
    enum Status { IN_GROUP, NOT_IN_GROUP, UNKNOWN }

    Status status(String owner);
}
