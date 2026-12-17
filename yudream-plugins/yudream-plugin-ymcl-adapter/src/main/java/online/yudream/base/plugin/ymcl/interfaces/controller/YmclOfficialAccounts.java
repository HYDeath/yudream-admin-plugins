package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.accountidentity.api.AccountIdentityApi;
import online.yudream.base.plugin.registrationprovision.api.WebsiteRoles;
import online.yudream.base.plugin.skin.api.PluginSkinProfile;
import online.yudream.base.plugin.skin.api.PluginSkinService;
import online.yudream.base.plugin.spi.core.PluginContext;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 正版 UUID → 站点关联（只读）。外部插件类型只出现在本类，由 {@link YmclOfficialAccountsGate} 按需加载。
 * <ul>
 *   <li>关联：account-identity 的生效正版身份（与 IdentityService.resolveOfficial 同一条记录、同一 ACTIVE 过滤）。</li>
 *   <li>角色名：该用户名下登记了此正版 UUID 的角色；没有则用注册落地的主号；再没有则取名下第一个角色。</li>
 *   <li>锁定：官网账号非 ACTIVE（停用），或该角色游戏登录已停用（退群锁号 / 解绑停用，registration-provision）。</li>
 * </ul>
 */
final class YmclOfficialAccounts {

    static final String OFFICIAL_TYPE = "official-minecraft";
    static final String OFFICIAL_PROVIDER = "mojang";

    private YmclOfficialAccounts() {
    }

    static Optional<YmclOfficialResolveController.LinkedAccount> find(PluginContext context, String officialUuid) {
        if (!context.dependencyAvailable("account-identity")) {
            throw new YmclOfficialResolveController.LookupUnavailableException("account-identity 未启用");
        }
        AccountIdentityApi identities = context.service("account-identity", AccountIdentityApi.class)
                .orElseThrow(() -> new YmclOfficialResolveController.LookupUnavailableException("account-identity 未提供服务"));
        Optional<String> owner = identities.findUserId(OFFICIAL_TYPE, OFFICIAL_PROVIDER, officialUuid);
        if (owner.isEmpty()) return Optional.empty();
        String userId = owner.get();

        PluginSkinProfile role = role(context, userId, officialUuid);
        String roleName = role != null ? role.name() : primaryName(context, userId);
        boolean locked = accountDisabled(context, userId) || (role != null && gameLoginLocked(context, role.uuid()));
        return Optional.of(new YmclOfficialResolveController.LinkedAccount(blankToNull(roleName), locked));
    }

    private static PluginSkinProfile role(PluginContext context, String userId, String officialUuid) {
        if (!context.dependencyAvailable("yudream-skin")) return null;
        Optional<PluginSkinService> skin = context.service("yudream-skin", PluginSkinService.class);
        if (skin.isEmpty()) return null;
        List<PluginSkinProfile> owned = skin.get().findProfilesByOwner(userId);
        for (PluginSkinProfile profile : owned) {
            String premium = skin.get().premiumUuid(profile.uuid()).map(YmclOfficialAccounts::plain).orElse("");
            if (officialUuid.equals(premium) || officialUuid.equals(plain(profile.uuid()))) return profile;
        }
        String primary = primaryName(context, userId);
        if (primary != null && !primary.isBlank()) {
            for (PluginSkinProfile profile : owned) {
                if (primary.equalsIgnoreCase(profile.name())) return profile;
            }
        }
        return owned.isEmpty() ? null : owned.get(0);
    }

    private static String primaryName(PluginContext context, String userId) {
        if (!context.dependencyAvailable("registration-provision")) return null;
        return context.service("registration-provision", WebsiteRoles.class).map(roles -> roles.primaryName(userId)).orElse(null);
    }

    private static boolean gameLoginLocked(PluginContext context, String profileUuid) {
        if (!context.dependencyAvailable("registration-provision")) return false;
        return context.service("registration-provision", WebsiteRoles.class)
                .map(roles -> roles.gameLoginLocked(profileUuid)).orElse(false);
    }

    private static boolean accountDisabled(PluginContext context, String userId) {
        long id;
        try {
            id = Long.parseLong(userId);
        } catch (NumberFormatException error) {
            return true;
        }
        return context.framework().users().findById(id).filter(user -> "ACTIVE".equals(user.status())).isEmpty();
    }

    private static String plain(String uuid) {
        return uuid == null ? "" : uuid.replace("-", "").toLowerCase(Locale.ROOT);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
