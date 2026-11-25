package online.yudream.plugin.webstatslookup.bootstrap;

import online.yudream.base.plugin.spi.annotation.PluginPermission;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import online.yudream.plugin.webstatslookup.application.RankingIngestService;
import online.yudream.plugin.webstatslookup.application.RankingService;
import online.yudream.plugin.webstatslookup.infrastructure.RankingRepository;
import online.yudream.plugin.webstatslookup.interfaces.controller.IngestRankingController;
import online.yudream.plugin.webstatslookup.interfaces.controller.PublicRankingController;

@PluginSpec(code = WebstatsLookupPlugin.CODE, name = "排行榜快照", version = WebstatsLookupPlugin.VERSION,
        description = "接收 YG-WebStats 推送的排行榜快照并向官网提供匿名只读接口")
@PluginPermissions({
        @PluginPermission(code = WebstatsLookupPlugin.INGEST, name = "推送排行榜",
                module = "排行榜快照", description = "授予游戏服统计插件写入排行榜快照的 API 密钥权限"),
        @PluginPermission(code = WebstatsLookupPlugin.MANAGE, name = "管理排行榜快照",
                module = "排行榜快照", description = "查看快照状态与人工校正排行数据")
})
public final class WebstatsLookupPlugin implements YuDreamPlugin {
    public static final String CODE = "webstats-lookup";
    public static final String VERSION = "0.1.0";
    public static final String INGEST = "plugin:webstats-lookup:ingest";
    public static final String MANAGE = "plugin:webstats-lookup:manage";

    @Override
    public void onEnable(PluginContext context) {
        RankingRepository repository = new RankingRepository(context.documents());
        context.registerHttpController(new PublicRankingController(new RankingService(repository)));
        context.registerHttpController(new IngestRankingController(new RankingIngestService(repository)));
    }
}
