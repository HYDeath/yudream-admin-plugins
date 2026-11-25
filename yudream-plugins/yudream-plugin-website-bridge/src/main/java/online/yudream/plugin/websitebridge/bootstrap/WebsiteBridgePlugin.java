package online.yudream.plugin.websitebridge.bootstrap;

import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import online.yudream.plugin.websitebridge.application.ContentImportService;
import online.yudream.plugin.websitebridge.application.PublicBridgeService;
import online.yudream.plugin.websitebridge.application.SettingsService;
import online.yudream.plugin.websitebridge.infrastructure.BridgeRepository;
import online.yudream.plugin.websitebridge.interfaces.controller.AdminBridgeController;
import online.yudream.plugin.websitebridge.interfaces.controller.PublicBridgeController;

@PluginSpec(code = WebsiteBridgePlugin.CODE, name = "官网桥接", version = WebsiteBridgePlugin.VERSION,
        description = "承接旧官网没有归属插件的三个读取面：站点在线状态、管理团队墙与建筑图集")
@PluginPermissions(@PluginPermission(code = WebsiteBridgePlugin.MANAGE, name = "管理官网桥接",
        module = "官网桥接", description = "配置在线状态探测目标，导入管理团队名单与建筑图集"))
public final class WebsiteBridgePlugin implements YuDreamPlugin {
    public static final String CODE = "website-bridge";
    public static final String VERSION = "0.1.0";
    public static final String MANAGE = "plugin:website-bridge:manage";

    @Override
    public void onEnable(PluginContext context) {
        BridgeRepository repository = new BridgeRepository(context.documents());
        SettingsService settings = new SettingsService(context.documents());
        ContentImportService imports = new ContentImportService(repository);
        PublicBridgeService service = new PublicBridgeService(repository, imports, settings);
        context.registerHttpController(new PublicBridgeController(service));
        context.registerHttpController(new AdminBridgeController(imports, settings));
    }
}
