package online.yudream.base.plugin.registrationprovision.api;

public interface WebsiteRoles {
    String primaryName(String owner);
    void ensureAlt(String owner, String playerName, String gamePassword);

    /**
     * 解绑小号时停用其游戏登录（密码锁定、免密路径关闭、映射停用）。幂等；未接入 YGLogin 或该 UUID 没有小号映射时无操作。
     * owner 为 null 表示管理员操作（按映射归属停用）。失败时抛异常，调用方不得继续解绑。
     */
    void revokeAlt(String owner, String playerUuid);

    /**
     * 退群等场景：停用该 UUID 的游戏登录，主号与小号均适用（同 revokeAlt 的锁定方式，保留角色名与官网账号，
     * 保存停用前的正版 / 皮肤库关联以便重新开通时恢复）。幂等；失败时抛异常，调用方保留绑定。
     */
    void revokeGameLogin(String owner, String playerUuid);

    /** 只读：该游戏档案的游戏登录是否已停用（退群锁号、小号解绑或主号停用）。UUID 无效或未知时为 false。 */
    default boolean gameLoginLocked(String profileUuid) {
        return false;
    }
}
