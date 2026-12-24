package online.yudream.base.plugin.registrationprovision.api;

public interface WebsiteRoles {
    String primaryName(String owner);
    /** 只读：主号开通（入驻）的时间，毫秒；还没开通或未知时为 0。 */
    default long joinedAt(String owner) {
        return 0;
    }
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

    /** 官网账号名下的一个游戏角色；locked 表示游戏登录已停用，lockReason 为停用原因（未停用或未知时为空串）。 */
    record RoleLogin(String owner, String uuid, String name, boolean primary, boolean locked, String lockReason) {}

    /**
     * 只读：该官网账号名下全部已开通的游戏角色（主号在前，含已停用的）。没有角色或未接入 YGLogin 时为空列表；
     * 读取失败时抛异常，调用方不得当作「没有角色」处理。
     */
    default java.util.List<RoleLogin> roleLogins(String owner) {
        throw new IllegalStateException("当前官网角色服务不支持按账号查询角色");
    }

    /** 只读：该 UUID 对应的官网角色；不是官网角色时为空，读取失败时抛异常。 */
    default java.util.Optional<RoleLogin> roleLogin(String profileUuid) {
        throw new IllegalStateException("当前官网角色服务不支持查询角色归属");
    }

    /** 每个官网账号的游戏 ID 上限，主号包含在内。 */
    int MAX_GAME_IDS = 2;

    /**
     * 只读：占用名额的游戏角色（含退群停用、仍保留的）；已解绑的小号与已解除的正版小号不占名额。
     * 读取失败时抛异常，调用方不得当作「没有角色」处理。
     */
    default java.util.List<RoleLogin> occupyingRoles(String owner) {
        return roleLogins(owner).stream().filter(role -> role.primary() || !role.locked()).toList();
    }
}
