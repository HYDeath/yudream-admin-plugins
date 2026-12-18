package online.yudream.base.plugin.registrationprovision.application;

import online.yudream.base.plugin.skin.api.PluginSkinPlayerReleaseGuard;
import online.yudream.base.plugin.skin.api.PluginSkinProfile;

import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * 阻止释放仍有游戏登录的官网角色名（BUG-012）。
 *
 * <p>删除/改名官网角色会让角色名可被他人重新认领，但共享登录库里的主号/小号映射与游戏密码仍在，
 * 旧密码仍能进入游戏。这里只读核对；核对失败时抛出异常，由 yudream-skin fail-closed。</p>
 */
public final class GameLoginReleaseGuard implements PluginSkinPlayerReleaseGuard {

    static final String REASON = "该角色已开通游戏登录，删除或改名后原游戏密码仍可进入游戏，暂不能操作；如需停用请联系管理员";

    private final BooleanSupplier configured;
    private final Predicate<String> hasGameLogin;
    private final Predicate<String> slotFreed;

    public GameLoginReleaseGuard(BooleanSupplier configured, Predicate<String> hasGameLogin, Predicate<String> slotFreed) {
        this.configured = configured;
        this.hasGameLogin = hasGameLogin;
        this.slotFreed = slotFreed;
    }

    public GameLoginReleaseGuard(BooleanSupplier configured, Predicate<String> hasGameLogin) {
        this(configured, hasGameLogin, uuid -> false);
    }

    /** 已解绑停用的小号不占两个游戏 ID 的名额。 */
    @Override
    public boolean slotFreed(PluginSkinProfile profile) {
        return profile != null && profile.uuid() != null && configured.getAsBoolean() && slotFreed.test(profile.uuid());
    }

    @Override
    public Optional<String> releaseBlockedReason(PluginSkinProfile profile) {
        if (profile == null || profile.uuid() == null || !configured.getAsBoolean()) return Optional.empty();
        return hasGameLogin.test(profile.uuid()) ? Optional.of(REASON) : Optional.empty();
    }
}
