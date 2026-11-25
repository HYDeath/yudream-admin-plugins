package online.yudream.plugin.websitecontent.bootstrap;

import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import online.yudream.plugin.websitecontent.application.ContentService;
import online.yudream.plugin.websitecontent.domain.ContentSchema;
import online.yudream.plugin.websitecontent.infrastructure.ContentRepository;
import online.yudream.plugin.websitecontent.interfaces.controller.AdminContentController;
import online.yudream.plugin.websitecontent.interfaces.controller.PublicContentController;

@online.yudream.base.plugin.spi.annotation.PluginFrontend(moduleName="website-content",menuTitle="官网活动",menuIcon="i-ri:gift-line",menuSort=78,
        styles={"style.css"},routes=@online.yudream.base.plugin.spi.annotation.PluginRoute(path="/platform/plugins/website-content/lotteries",
        name="website-content-lotteries",title="抽奖管理",component="website-content/Lotteries",permission=WebsiteContentPlugin.MANAGE,sort=10))
@PluginSpec(code = WebsiteContentPlugin.CODE, name = "官网内容", version = WebsiteContentPlugin.VERSION,
        description = "官网新闻、更新日志、里程碑与路线图的公开读取及显式发布导入")
@PluginPermissions(@PluginPermission(code = WebsiteContentPlugin.MANAGE, name = "管理官网内容",
        module = "官网内容", description = "查看内容并导入公开记录，不允许覆盖已有内容"))
public final class WebsiteContentPlugin implements YuDreamPlugin {
    public static final String CODE = "website-content";
    public static final String VERSION = "0.3.2";
    public static final String MANAGE = "plugin:website-content:manage";

    @Override
    public void onEnable(PluginContext context) {
        // Construction and registration only; storage is not touched until an HTTP request arrives.
        ContentSchema schema = new ContentSchema();
        ContentService service = new ContentService(new ContentRepository(context.documents()), schema);
        context.registerHttpController(new PublicContentController(service));
        context.registerHttpController(new AdminContentController(service));
        var lotteries=new online.yudream.plugin.websitecontent.application.LotteryService((server, uuid, from, to) ->
                context.service("minecraft-server", online.yudream.base.plugin.minecraft.api.PluginMinecraftService.class)
                        .orElseThrow(() -> new online.yudream.plugin.websitecontent.domain.ContentException(503,"PLAYTIME_UNAVAILABLE","在线统计暂不可用，请稍后重试"))
                        .minecraftOnlineWindow(server, uuid, from, to)
                        .map(online.yudream.base.plugin.minecraft.api.PluginMinecraftOnlineWindow::onlineMillis).orElse(0L));
        context.registerHttpController(new online.yudream.plugin.websitecontent.interfaces.controller.LotteryController(lotteries,
                () -> context.service("minecraft-server",online.yudream.base.plugin.minecraft.api.PluginMinecraftService.class)
                        .stream().flatMap(s -> s.minecraftServers(false).stream())
                        .map(s -> java.util.Map.of("label",s.name(),"value",s.id())).toList()));
        var worker=java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            var thread=new Thread(r,"website-lottery-draw");thread.setDaemon(true);return thread;
        });
        context.onDispose(worker::shutdownNow);
        worker.scheduleWithFixedDelay(() -> {
            try { lotteries.drawDue(); }
            catch (RuntimeException e) { System.getLogger(CODE).log(System.Logger.Level.WARNING,"定时开奖稍后重试"); }
        },5,15,java.util.concurrent.TimeUnit.SECONDS);
    }
}
