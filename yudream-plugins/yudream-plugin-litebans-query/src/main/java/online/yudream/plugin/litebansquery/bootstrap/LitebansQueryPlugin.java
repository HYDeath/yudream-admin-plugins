package online.yudream.plugin.litebansquery.bootstrap;

import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import online.yudream.plugin.litebansquery.application.SnapshotService;
import online.yudream.plugin.litebansquery.domain.SnapshotSchema;
import online.yudream.plugin.litebansquery.infrastructure.SnapshotRepository;
import online.yudream.plugin.litebansquery.interfaces.controller.AdminSnapshotController;
import online.yudream.plugin.litebansquery.interfaces.controller.PublicSnapshotController;

@PluginSpec(code = LitebansQueryPlugin.CODE, name = "LiteBans快照", version = LitebansQueryPlugin.VERSION,
        description = "合法公开 API 测试快照的匿名读取；不连接 LiteBans 实时服务或数据库")
@PluginPermissions(@PluginPermission(code = LitebansQueryPlugin.MANAGE, name = "管理 LiteBans 快照",
        module = "LiteBans 快照", description = "导入合法公开 API 快照记录与证据"))
public final class LitebansQueryPlugin implements YuDreamPlugin {
    public static final String CODE = "litebans-query";
    public static final String VERSION = "0.1.2";
    public static final String MANAGE = "plugin:litebans-query:manage";

    @Override
    public void onEnable(PluginContext context) {
        SnapshotService service = new SnapshotService(new SnapshotRepository(context.documents()), new SnapshotSchema());
        context.registerHttpController(new PublicSnapshotController(service));
        context.registerHttpController(new AdminSnapshotController(service));
    }
}
