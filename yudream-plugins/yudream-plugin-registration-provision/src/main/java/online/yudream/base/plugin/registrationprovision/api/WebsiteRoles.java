package online.yudream.base.plugin.registrationprovision.api;

public interface WebsiteRoles {
    String primaryName(String owner);
    void ensureAlt(String owner, String playerName, String gamePassword);

    /**
     * 解绑小号时停用其游戏登录（密码锁定、免密路径关闭、映射停用）。幂等；未接入 YGLogin 或该 UUID 没有小号映射时无操作。
     * owner 为 null 表示管理员操作（按映射归属停用）。失败时抛异常，调用方不得继续解绑。
     */
    void revokeAlt(String owner, String playerUuid);
}
