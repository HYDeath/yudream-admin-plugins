package online.yudream.base.plugin.mcguild.bootstrap;

import java.net.http.HttpClient;
import java.time.Duration;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.mcguild.application.service.GuildBindingService;
import online.yudream.base.plugin.mcguild.application.service.GuildLogoService;
import online.yudream.base.plugin.mcguild.application.service.GuildQueryService;
import online.yudream.base.plugin.mcguild.application.service.GuildSettingsService;
import online.yudream.base.plugin.mcguild.application.service.GuildSyncScheduler;
import online.yudream.base.plugin.mcguild.application.service.GuildSyncService;
import online.yudream.base.plugin.mcguild.domain.repo.GuildRepository;
import online.yudream.base.plugin.mcguild.infrastructure.image.LogoNormalizer;
import online.yudream.base.plugin.mcguild.infrastructure.repository.GuildDocumentRepository;
import online.yudream.base.plugin.mcguild.infrastructure.storage.GuildLogoStore;
import online.yudream.base.plugin.mcguild.infrastructure.support.GuildSnapshotParser;
import online.yudream.base.plugin.mcguild.interfaces.controller.GuildAdminController;
import online.yudream.base.plugin.mcguild.interfaces.controller.GuildPublicController;
import online.yudream.base.plugin.mcguild.interfaces.controller.GuildUserController;
import online.yudream.base.plugin.spi.annotation.PluginFrontend;
import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginRoute;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;

/**
 * 公会插件入口：只做装配、注册与生命周期清理。
 *
 * <p>PlayerGuild 是 Minecraft 服务端插件，本站不直连它的数据库（插件契约里没有 JDBC，
 * 也不该把服务器数据库凭据放进官网进程）。数据链路是「游戏侧导出 → 本站快照」：
 * 后台配置导出地址定时拉取，或由管理员上传/接口推送一份全量导出。</p>
 */
@PluginSpec(code = McGuildPlugin.CODE, name = "Minecraft 公会", version = "1.0.0",
        description = "接入 PlayerGuild 公会数据：公会总览、详情、排行榜，玩家以 UUID 为锚自助上传公会 LOGO。")
@PluginPermissions({
        @PluginPermission(code = McGuildPlugin.VIEW_PERMISSION, name = "查看 Minecraft 公会", module = "平台插件",
                description = "查看公会总览、详情与排行榜，并管理自己的 UUID 绑定"),
        @PluginPermission(code = McGuildPlugin.MANAGE_PERMISSION, name = "管理 Minecraft 公会", module = "平台插件",
                description = "配置术语与同步周期、执行数据同步、审核 UUID 绑定、维护公会 LOGO")
})
@PluginFrontend(
        moduleName = "mc-guild",
        menuTitle = "公会",
        menuIcon = "i-ri:team-line",
        menuSort = 62,
        styles = {"style.css"},
        routes = {
                @PluginRoute(path = "/platform/plugins/mc-guild/guilds", name = "mc-guild-list",
                        title = "公会总览", icon = "i-ri:team-line", component = "mc-guild/Guilds",
                        permission = McGuildPlugin.VIEW_PERMISSION, sort = 10),
                @PluginRoute(path = "/platform/plugins/mc-guild/my", name = "mc-guild-my",
                        title = "我的公会", icon = "i-ri:user-star-line", component = "mc-guild/MyGuild",
                        permission = McGuildPlugin.VIEW_PERMISSION, sort = 20),
                @PluginRoute(path = "/platform/plugins/mc-guild/rankings", name = "mc-guild-rankings",
                        title = "公会排行", icon = "i-ri:trophy-line", component = "mc-guild/Rankings",
                        permission = McGuildPlugin.VIEW_PERMISSION, sort = 30),
                @PluginRoute(path = "/platform/plugins/mc-guild/sync", name = "mc-guild-sync",
                        title = "数据同步", icon = "i-ri:refresh-line", component = "mc-guild/Sync",
                        permission = McGuildPlugin.MANAGE_PERMISSION, sort = 40),
                @PluginRoute(path = "/platform/plugins/mc-guild/bindings", name = "mc-guild-bindings",
                        title = "UUID 绑定", icon = "i-ri:link", component = "mc-guild/Bindings",
                        permission = McGuildPlugin.MANAGE_PERMISSION, sort = 50),
                @PluginRoute(path = "/platform/plugins/mc-guild/settings", name = "mc-guild-settings",
                        title = "公会设置", icon = "i-ri:settings-3-line", component = "mc-guild/Settings",
                        permission = McGuildPlugin.MANAGE_PERMISSION, sort = 60),
                // 官网公开页：匿名可访问，注入站点导航
                @PluginRoute(path = "/guilds", name = "mc-guild-public", title = "公会",
                        icon = "i-ri:team-line", component = "mc-guild/PublicGuilds",
                        hideInMenu = true, publicAccess = true, siteNav = true)
        }
)
public final class McGuildPlugin implements YuDreamPlugin {

    public static final String CODE = "mc-guild";
    public static final String VIEW_PERMISSION = "plugin:mc-guild:view";
    public static final String MANAGE_PERMISSION = "plugin:mc-guild:manage";

    @Override
    public void onEnable(PluginContext context) {
        // 图像缩放用 JDK 自带 ImageIO；无头模式下必须显式关闭 GUI 相关初始化，
        // 否则部分 JDK 构建在服务器上会尝试连接 X11/桌面会话。
        System.setProperty("java.awt.headless", "true");
        if (GraphicsEnvironmentHolder.available()) {
            LogoNormalizer.warmUp();
        }
        ObjectMapper mapper = new ObjectMapper();
        GuildRepository repository = new GuildDocumentRepository(context.documents());
        GuildSettingsService settingsService = new GuildSettingsService(repository);
        GuildBindingService bindings = new GuildBindingService(repository, settingsService);
        GuildQueryService query = new GuildQueryService(repository, settingsService, bindings);
        GuildLogoStore logoStore = new GuildLogoStore(context.files());
        GuildLogoService logos = new GuildLogoService(repository, settingsService, bindings, logoStore);
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        context.onDispose(http::close);
        GuildSyncService syncService = new GuildSyncService(repository, settingsService,
                new GuildSnapshotParser(mapper), http);
        GuildSyncScheduler scheduler = new GuildSyncScheduler(settingsService, syncService);
        scheduler.start();
        context.onDispose(scheduler);

        context.registerHttpController(new GuildPublicController(query, logos, settingsService));
        context.registerHttpController(new GuildUserController(query, bindings, logos));
        context.registerHttpController(new GuildAdminController(settingsService, syncService, bindings, logos, query));
    }

    /** 图像子系统惰性探测：无头环境也能解码 PNG/JPEG，但初始化失败时降级为只拒绝 WebP。 */
    private static final class GraphicsEnvironmentHolder {
        private GraphicsEnvironmentHolder() {
        }

        static boolean available() {
            try {
                java.awt.GraphicsEnvironment.isHeadless();
                return true;
            } catch (Throwable error) {
                return false;
            }
        }
    }
}
