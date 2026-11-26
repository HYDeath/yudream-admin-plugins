package online.yudream.plugin.gameassistant.bootstrap;

import online.yudream.base.plugin.spi.annotation.*;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.base.plugin.spi.system.messaging.PluginInteractionFilter;
import online.yudream.plugin.gameassistant.application.*;
import online.yudream.plugin.gameassistant.infrastructure.GameHttpClient;
import online.yudream.plugin.gameassistant.interfaces.*;
import java.time.Clock;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

@PluginSpec(code = GameAssistantPlugin.CODE, name = "游戏助手", version = "1.0.2", description = "Steam、小黑盒与 Epic 游戏信息查询")
@PluginPermissions({
        @PluginPermission(code = GameAssistantPlugin.VIEW, name = "查询游戏信息", module = "游戏助手", description = "查看公开游戏价格、资料与免费领取信息"),
        @PluginPermission(code = GameAssistantPlugin.CONFIG, name = "配置游戏助手", module = "游戏助手", description = "配置游戏查询、群链接预览与 Epic 更新推送")
})
@PluginFrontend(moduleName = "gameAssistant", menuTitle = "游戏助手", menuIcon = "i-ri:gamepad-line", menuSort = 69, styles = {"style.css"}, routes = {
        @PluginRoute(path = "/platform/plugins/game-assistant/query", name = "platform-plugin-game-assistant-query", title = "游戏查询", icon = "i-ri:search-line", component = "game-assistant/Query", permission = GameAssistantPlugin.VIEW, sort = 10),
        @PluginRoute(path = "/platform/plugins/game-assistant/admin/settings", name = "platform-plugin-game-assistant-settings", title = "助手设置", icon = "i-ri:settings-3-line", component = "game-assistant/Settings", permission = GameAssistantPlugin.CONFIG, sort = 20)
})
public final class GameAssistantPlugin implements YuDreamPlugin {
    public static final String CODE = "game-assistant", VIEW = "plugin:game-assistant:view", CONFIG = "plugin:game-assistant:config";
    private GameDeliveryService delivery;
    @Override public void onEnable(PluginContext context) {
        var client = new GameHttpClient();
        context.onDispose(client::close);
        var steam = new SteamGameService(client, Clock.systemUTC());
        var epic = new EpicFreeGameService(client, Clock.systemUTC());
        var settings = new GameSettingsService(context.documents());
        delivery = new GameDeliveryService(steam, epic, settings, context.framework().messaging(), context.framework().render(), context.templateRenderer());
        context.onDispose(delivery::close);
        context.registerAiTool(GameTools.steam(steam, settings));
        context.registerAiTool(GameTools.epic(epic, settings));
        context.registerHttpController(new GameController(new GameHttpFacade(steam, epic, settings, delivery, context.framework().messaging())));
        context.interactions().onMessage(new PluginInteractionFilter(Set.of("message_receive"), null, null, null), delivery::onMessage);
        var scheduler = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("game-assistant-epic-check").factory());
        context.onDispose(scheduler::shutdownNow);
        scheduler.scheduleWithFixedDelay(() -> {
            try { delivery.tick(); }
            catch (RuntimeException error) { Logger.getLogger(GameAssistantPlugin.class.getName()).log(Level.WARNING, "Epic 更新检查暂时失败", error); }
        }, 60, 300, TimeUnit.SECONDS);
    }
    @PluginCommand(code = "game-assistant.steam", command = "steamprice", name = "Steam 查价", description = "查询价格、史低、促销、区价或资料", allowAnonymous = true)
    public void steam(PluginCommandContext command, PluginContext context) { delivery.command(command, false, false); }
    @PluginCommand(code = "game-assistant.steam-cn", command = "steam查价", name = "Steam 查价", description = "查询 Steam 游戏价格", allowAnonymous = true)
    public void steamChinese(PluginCommandContext command, PluginContext context) { delivery.command(command, false, false); }
    @PluginCommand(code = "game-assistant.heybox", command = "小黑盒", name = "小黑盒游戏详情", description = "查询游戏资料并预览详情页", allowAnonymous = true)
    public void heybox(PluginCommandContext command, PluginContext context) { delivery.command(command, true, false); }
    @PluginCommand(code = "game-assistant.epic", command = "epic", name = "Epic 免费游戏", description = "查询当前免费游戏与下期预告", allowAnonymous = true)
    public void epic(PluginCommandContext command, PluginContext context) { delivery.command(command, false, true); }
}
