package online.yudream.plugin.marriagelookup.bootstrap;

import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import online.yudream.plugin.marriagelookup.application.MarriageImportService;
import online.yudream.plugin.marriagelookup.application.MarriageService;
import online.yudream.plugin.marriagelookup.infrastructure.MarriageRepository;
import online.yudream.plugin.marriagelookup.interfaces.controller.AdminMarriageController;
import online.yudream.plugin.marriagelookup.interfaces.controller.PublicMarriageController;

@PluginSpec(code = MarriageLookupPlugin.CODE, name = "婚契快照", version = MarriageLookupPlugin.VERSION,
        description = "显式导入的 YG-Marriage 快照的匿名读取：婚契、鸳盟榜、贺礼与和离记录，只含玩家名")
@PluginPermissions(@PluginPermission(code = MarriageLookupPlugin.MANAGE, name = "管理婚契快照",
        module = "婚契快照", description = "导入婚契、贺礼与和离记录的脱敏快照"))
public final class MarriageLookupPlugin implements YuDreamPlugin {
    public static final String CODE = "marriage-lookup";
    public static final String VERSION = "0.1.0";
    public static final String MANAGE = "plugin:marriage-lookup:manage";

    @Override
    public void onEnable(PluginContext context) {
        MarriageRepository repository = new MarriageRepository(context.documents());
        context.registerHttpController(new PublicMarriageController(new MarriageService(repository)));
        context.registerHttpController(new AdminMarriageController(new MarriageImportService(repository)));
    }
}
