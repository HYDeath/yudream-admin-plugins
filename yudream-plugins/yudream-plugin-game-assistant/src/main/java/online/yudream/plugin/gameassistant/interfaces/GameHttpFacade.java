package online.yudream.plugin.gameassistant.interfaces;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.http.*;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingService;
import online.yudream.plugin.gameassistant.application.*;
import java.util.Map;

public final class GameHttpFacade {
    private final SteamGameService steam;
    private final EpicFreeGameService epic;
    private final GameSettingsService settings;
    private final GameDeliveryService delivery;
    private final PluginMessagingService messaging;
    private final ObjectMapper json = new ObjectMapper();
    public GameHttpFacade(SteamGameService steam, EpicFreeGameService epic, GameSettingsService settings, GameDeliveryService delivery, PluginMessagingService messaging) {
        this.steam = steam; this.epic = epic; this.settings = settings; this.delivery = delivery; this.messaging = messaging;
    }
    public PluginHttpResponse steam(PluginHttpRequest request) {
        if (!settings.get().steamEnabled()) throw new IllegalStateException("管理员已暂停 Steam 查询");
        return PluginHttpResponse.ok(steam.query(query(request, "game"), query(request, "mode"), country(request)));
    }
    public PluginHttpResponse epic(PluginHttpRequest request) {
        if (!settings.get().epicEnabled()) throw new IllegalStateException("管理员已暂停 Epic 查询");
        return PluginHttpResponse.ok(epic.query(country(request), !query(request, "includeUpcoming").equals("false")));
    }
    public PluginHttpResponse screenshot(PluginHttpRequest request) {
        if (!settings.get().steamEnabled()) throw new IllegalStateException("管理员已暂停 Steam 查询");
        var image = delivery.screenshot(query(request, "appId"));
        return new PluginHttpResponse(200, Map.of("Cache-Control", "no-store"), image.contentType(), image.content(), false);
    }
    public PluginHttpResponse settings() { return PluginHttpResponse.ok(settings.get()); }
    public PluginHttpResponse saveSettings(PluginHttpRequest request) { return PluginHttpResponse.ok(settings.save(read(request, GameSettingsService.Settings.class))); }
    public PluginHttpResponse group(PluginHttpRequest request) {
        String connection = query(request, "connectionId"), channel = query(request, "channelId");
        checkGroup(connection, channel);
        return PluginHttpResponse.ok(settings.group(connection, channel));
    }
    public PluginHttpResponse saveGroup(PluginHttpRequest request) {
        var group = read(request, GameSettingsService.GroupSettings.class); checkGroup(group.connectionId(), group.channelId());
        return PluginHttpResponse.ok(settings.save(group));
    }
    public PluginHttpResponse connections() { return PluginHttpResponse.ok(messaging.connections()); }
    public PluginHttpResponse groups(PluginHttpRequest request) { return PluginHttpResponse.ok(messaging.groups(query(request, "connectionId"))); }
    private void checkGroup(String connection, String channel) {
        if (messaging.connections().stream().noneMatch(item -> connection.equals(item.id()))) throw new IllegalArgumentException("机器人连接不存在或不可用");
        if (messaging.groups(connection).stream().noneMatch(item -> channel.equals(item.id()))) throw new IllegalArgumentException("群聊不存在或不可访问");
    }
    private String country(PluginHttpRequest request) { String country = query(request, "country"); return country.isBlank() ? settings.get().defaultCountry() : country; }
    private static String query(PluginHttpRequest request, String key) { var values = request.query().get(key); return values == null || values.isEmpty() ? "" : values.getFirst().strip(); }
    private <T> T read(PluginHttpRequest request, Class<T> type) {
        if (request.body() == null || request.body().length() > 8192) throw new IllegalArgumentException("请求正文缺失或过长");
        try {
            T result = json.readValue(request.body(), type);
            if (result == null) throw new IllegalArgumentException("请求正文不能为空");
            return result;
        }
        catch (JsonProcessingException error) { throw new IllegalArgumentException("请求格式不正确"); }
    }
}
