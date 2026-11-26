package online.yudream.base.plugin.accountidentity.bootstrap;

import online.yudream.base.plugin.accountidentity.api.AccountIdentityApi;
import online.yudream.base.plugin.accountidentity.application.IdentityService;
import online.yudream.base.plugin.accountidentity.application.IdentitySettings;
import online.yudream.base.plugin.accountidentity.infrastructure.IdentityRepository;
import online.yudream.base.plugin.accountidentity.interfaces.IdentityController;
import online.yudream.base.plugin.accountidentity.interfaces.LegacyMigrationController;
import online.yudream.base.plugin.accountidentity.migration.LegacyMigrationService;
import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;

@PluginSpec(code = AccountIdentityPlugin.CODE, name = "账号身份", version = AccountIdentityPlugin.VERSION,
        description = "统一站点用户、QQ、B站、正版 UUID、皮肤角色和 YGLogin 离线档案的身份关联")
@PluginPermissions({
        @PluginPermission(code = AccountIdentityPlugin.USE_PERMISSION, name = "使用账号身份", module = "账号身份",
                description = "查看自己的身份关联并生成站点认领码"),
        @PluginPermission(code = AccountIdentityPlugin.MANAGE_PERMISSION, name = "管理账号身份", module = "账号身份",
                description = "查看、撤销和迁移账号身份关联")
})
public final class AccountIdentityPlugin implements YuDreamPlugin {
    public static final String CODE = "account-identity";
    public static final String VERSION = "0.1.1";
    public static final String USE_PERMISSION = "plugin:account-identity:use";
    public static final String MANAGE_PERMISSION = "plugin:account-identity:manage";

    @Override
    public void onEnable(PluginContext context) {
        IdentityService service = new IdentityService(new IdentityRepository(context.documents()));
        IdentitySettings settings = new IdentitySettings(context);
        context.exposeService(AccountIdentityApi.class, service);
        java.util.function.Function<String, java.util.Map<String, Object>> officialRefresher = null;
        if (context.dependencyAvailable("yudream-skin")) {
            try {
                // 正版身份：yudream-skin 验证到官方档案（绑定/续签/微软登录/改名）后同步 official-minecraft 关联。
                context.registerExtension(online.yudream.base.plugin.skin.api.PluginOfficialProfileSync.class,
                        new online.yudream.base.plugin.accountidentity.application.OfficialIdentitySync(service));
                officialRefresher = uuid -> context.service("yudream-skin",
                                online.yudream.base.plugin.skin.api.PluginSkinService.class)
                        .orElseThrow(() -> new IllegalStateException("正版档案服务暂不可用"))
                        .refreshOfficialProfile(uuid);
            } catch (LinkageError ignored) {
                // yudream-skin 版本过旧：正版身份同步与改名回推不可用，其余身份能力照常。
            }
        }
        context.registerHttpController(new IdentityController(service, settings, officialRefresher));
        context.registerHttpController(new LegacyMigrationController(
                new LegacyMigrationService(service, context.framework().users())));
    }
}
