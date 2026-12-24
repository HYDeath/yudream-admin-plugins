package online.yudream.base.plugin.registrationprovision.bootstrap;

import online.yudream.base.plugin.registrationprovision.application.PremiumRenames;
import online.yudream.base.plugin.registrationprovision.application.ProvisionService;
import online.yudream.base.plugin.registrationprovision.application.ProvisionSettings;
import online.yudream.base.plugin.registrationprovision.infrastructure.ProvisionRepository;
import online.yudream.base.plugin.registrationprovision.interfaces.ProvisionController;
import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;

@PluginSpec(code = RegistrationProvisionPlugin.CODE, name = "注册落地", version = RegistrationProvisionPlugin.VERSION,
        description = "注册审核通过后的幂等账号、角色和服务器联动落地")
@PluginPermissions({
        @PluginPermission(code = RegistrationProvisionPlugin.USE_PERMISSION, name = "查看注册落地", module = "注册落地", description = "查看自己的注册落地状态"),
        @PluginPermission(code = RegistrationProvisionPlugin.MANAGE_PERMISSION, name = "执行注册落地", module = "注册落地", description = "为审核通过的用户执行幂等落地")
})
public final class RegistrationProvisionPlugin implements YuDreamPlugin {
    public static final String CODE = "registration-provision";
    public static final String VERSION = "0.3.23";
    public static final String USE_PERMISSION = "plugin:registration-provision:use";
    public static final String MANAGE_PERMISSION = "plugin:registration-provision:manage";

    @Override
    public void onEnable(PluginContext context) {
        ProvisionSettings settings = new ProvisionSettings(context.documents());
        ProvisionService service = new ProvisionService(context, new ProvisionRepository(context.documents()), settings);
        context.exposeService(online.yudream.base.plugin.registrationprovision.api.WebsiteRoles.class, service);
        context.exposeService(online.yudream.base.plugin.registrationprovision.api.WebsitePrimaryAdmission.class, service);
        context.exposeService(online.yudream.base.plugin.registrationprovision.api.WebsiteAccounts.class, service);
        context.registerHttpController(new ProvisionController(service, settings));
        warnMissingPrivileges();
        PremiumRenames renames = startRenames(context, service);
        // BUG-012：仍有游戏登录的角色不得被 yudream-skin 删除或改名释放角色名。
        if (context.dependencyAvailable("yudream-skin")) {
            try {
                var repository = new ProvisionRepository(context.documents());
                var logins = new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles(repository::slotFreed);
                context.registerExtension(online.yudream.base.plugin.skin.api.PluginSkinPlayerReleaseGuard.class,
                        new online.yudream.base.plugin.registrationprovision.application.GameLoginReleaseGuard(
                                logins::configured, logins::hasGameLogin,
                                uuid -> logins.mappingsByUuid(uuid).stream().anyMatch(role -> !role.primary() && role.revoked())
                                        && repository.slotFreed(uuid.replace("-", "").toLowerCase(java.util.Locale.ROOT))));
                // 正版角色：premiumId 与官方改名同步到共享登录库（Microsoft 登录 / 定时续签 / YGLogin 改名回推）。
                context.registerExtension(online.yudream.base.plugin.skin.api.PluginOfficialProfileSync.class,
                        new online.yudream.base.plugin.registrationprovision.application.OfficialProfileLoginSync(
                                online.yudream.base.plugin.registrationprovision.application.OfficialProfileLoginSync.of(logins),
                                new ProvisionRepository(context.documents()), renames::refresh));
                // 皮肤库登录开关：官网角色页开启后写 YGLogin skinId，进服走官网皮肤库免密。
                context.registerExtension(online.yudream.base.plugin.skin.api.PluginSkinGameLogin.class,
                        new online.yudream.base.plugin.registrationprovision.application.SkinGameLogin(
                                online.yudream.base.plugin.registrationprovision.application.SkinGameLogin.of(logins)));
            } catch (LinkageError ignored) {
                // yudream-skin 未安装或版本过旧：没有可释放的官网角色，守卫无需注册。
            }
        }
    }

    /** 正版改名同步：已改名进服的每分钟更正一次，互相占用旧名的每小时巡检一次。 */
    private static PremiumRenames startRenames(PluginContext context, ProvisionService service) {
        var repository = new ProvisionRepository(context.documents());
        var worker = java.util.concurrent.Executors.newScheduledThreadPool(2, task -> {
            Thread thread = new Thread(task, "registration-provision-renames");
            thread.setDaemon(true);
            return thread;
        });
        var renames = new PremiumRenames(context, repository,
                new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles(repository::slotFreed),
                new online.yudream.base.plugin.registrationprovision.infrastructure.OfficialNames(),
                service::followPrimaryName, worker, System::currentTimeMillis);
        service.attachRenames(renames);
        worker.scheduleWithFixedDelay(quietly(renames::healDrifted), 1, 1, java.util.concurrent.TimeUnit.MINUTES);
        worker.scheduleWithFixedDelay(quietly(renames::sweep), 10, 60, java.util.concurrent.TimeUnit.MINUTES);
        context.onDispose(worker::shutdownNow);
        return renames;
    }

    /** 定时任务抛出异常后不会再执行，所以在这里拦下。 */
    private static Runnable quietly(Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException | LinkageError error) {
                System.getLogger("registration-provision").log(System.Logger.Level.WARNING, "正版改名同步本轮失败：{0}", error.toString());
            }
        };
    }

    /** 启动时后台核对共享登录库写权限；缺权限只记 WARNING（不阻断启用），管理员可查 GET /admin/db-privileges。 */
    private static void warnMissingPrivileges() {
        Thread.ofVirtual().name("registration-provision-privilege-probe").start(() -> {
            var log = System.getLogger("registration-provision");
            try {
                var report = new online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles().privilegeReport();
                if (report.configured() && !report.missing().isEmpty()) {
                    log.log(System.Logger.Level.WARNING, "YGLogin 共享登录库缺少写权限，正版绑定/正版改名同步会失败：{0}；补授：{1}",
                            String.join("；", report.missing()), String.join(" ", report.grants()));
                }
            } catch (RuntimeException error) {
                log.log(System.Logger.Level.WARNING, "YGLogin 共享登录库权限核对失败：{0}", error.getMessage());
            }
        });
    }
}
