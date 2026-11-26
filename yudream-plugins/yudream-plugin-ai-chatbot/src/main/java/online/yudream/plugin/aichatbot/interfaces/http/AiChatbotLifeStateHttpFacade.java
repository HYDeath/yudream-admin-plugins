package online.yudream.plugin.aichatbot.interfaces.http;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotLifeState;
import online.yudream.plugin.aichatbot.application.service.AiChatbotLifeStateService;
import online.yudream.plugin.aichatbot.interfaces.support.JsonSupport;

public final class AiChatbotLifeStateHttpFacade {
    private final AiChatbotLifeStateService life;
    private final FrameworkServices framework;
    public record GenerateRequest(String connectionId, String channelId, String requirements) { }

    public AiChatbotLifeStateHttpFacade(AiChatbotLifeStateService life, FrameworkServices framework) {
        this.life = life; this.framework = framework;
    }
    public PluginHttpResponse settings(PluginHttpRequest request) {
        String connection = query(request, "connectionId"), channel = query(request, "channelId");
        checkGroup(connection, channel);
        return PluginHttpResponse.ok(life.settings(connection, channel));
    }
    public PluginHttpResponse saveSettings(PluginHttpRequest request) {
        var body = JsonSupport.read(request.body(), AiChatbotLifeState.Settings.class);
        if (body == null) throw new IllegalArgumentException("生活状态配置不能为空");
        checkGroup(body.connectionId(), body.channelId());
        return PluginHttpResponse.ok(life.saveSettings(body));
    }
    public PluginHttpResponse status(PluginHttpRequest request) {
        String connection = query(request, "connectionId"), channel = query(request, "channelId");
        checkGroup(connection, channel);
        return PluginHttpResponse.ok(life.status(connection, channel));
    }
    public PluginHttpResponse day(PluginHttpRequest request) {
        String connection = query(request, "connectionId"), channel = query(request, "channelId");
        checkGroup(connection, channel);
        return PluginHttpResponse.ok(life.day(connection, channel, query(request, "date")));
    }
    public PluginHttpResponse generate(PluginHttpRequest request) {
        var body = JsonSupport.read(request.body(), GenerateRequest.class);
        if (body == null) throw new IllegalArgumentException("生成请求不能为空");
        checkGroup(body.connectionId(), body.channelId());
        return PluginHttpResponse.ok(life.generateNow(body.connectionId(), body.channelId(), body.requirements()));
    }
    public PluginHttpResponse connections() { return PluginHttpResponse.ok(framework.messaging().connections()); }
    public PluginHttpResponse groups(PluginHttpRequest request) { return PluginHttpResponse.ok(framework.messaging().groups(query(request, "connectionId"))); }
    public PluginHttpResponse providers() { return PluginHttpResponse.ok(framework.ai().providers()); }
    private void checkGroup(String connection, String channel) {
        AiChatbotLifeState.requireScope(connection, channel);
        if (framework.messaging().connections().stream().noneMatch(item -> connection.equals(item.id()))) throw new IllegalArgumentException("机器人连接不存在");
        if (framework.messaging().groups(connection).stream().noneMatch(item -> channel.equals(item.id()))) throw new IllegalArgumentException("群聊不存在或不可访问");
    }
    private String query(PluginHttpRequest request, String key) {
        var values = request.query().get(key);
        return values == null || values.isEmpty() ? "" : values.getFirst().strip();
    }
}
