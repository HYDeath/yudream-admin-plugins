package online.yudream.base.plugin.skin.api;

/**
 * 皮肤库登录（游戏端免密）扩展点。
 *
 * <p>registration-provision 实现本接口并通过 {@code registerExtension} 注册；yudream-skin 只负责
 * 校验角色归属并把开关转交给它。开启后该角色对应的游戏档案只能用官网皮肤库（外置登录）进服，
 * 关闭后恢复游戏密码登录。默认关闭。</p>
 */
public interface PluginSkinGameLogin {

    /**
     * @param available 该角色已开通游戏登录、可以切换
     * @param enabled   已启用皮肤库登录
     * @param premium   正版角色（走正版验证，不提供皮肤库登录）
     * @param reason    不可切换时的中文原因
     */
    record State(boolean available, boolean enabled, boolean premium, String reason) {
    }

    /** 只读查询；profile 已由 yudream-skin 校验归属。 */
    State state(PluginSkinProfile profile);

    /** 开启或关闭；不满足条件时抛 IllegalStateException（中文原因）。 */
    State update(PluginSkinProfile profile, boolean enabled);
}
