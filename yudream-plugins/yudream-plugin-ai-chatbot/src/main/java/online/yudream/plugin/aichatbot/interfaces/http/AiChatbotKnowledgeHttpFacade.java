package online.yudream.plugin.aichatbot.interfaces.http;

import online.yudream.base.plugin.spi.http.*;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotKnowledge.*;
import online.yudream.plugin.aichatbot.application.service.*;
import online.yudream.plugin.aichatbot.interfaces.support.JsonSupport;

import java.util.Map;

public final class AiChatbotKnowledgeHttpFacade {
    private final AiChatbotKnowledgeService knowledge;
    private final AiChatbotKnowledgeAutomation automation;
    private final AiChatbotKnowledgeIndexService indexes;
    private final FrameworkServices framework;
    public AiChatbotKnowledgeHttpFacade(AiChatbotKnowledgeService knowledge, AiChatbotKnowledgeAutomation automation, AiChatbotKnowledgeIndexService indexes, FrameworkServices framework) {
        this.knowledge = knowledge; this.automation = automation; this.indexes = indexes; this.framework = framework;
    }
    public PluginHttpResponse page(PluginHttpRequest request) {
        String connection = query(request, "connectionId"), channel = query(request, "channelId");
        AiChatbotKnowledgeService.scopeKey(connection, channel);
        return PluginHttpResponse.ok(knowledge.page(connection, channel, query(request, "query"), query(request, "kind"), query(request, "status"), integer(request, "page", 1), integer(request, "size", 20)));
    }
    public PluginHttpResponse save(PluginHttpRequest request) {
        Save body = JsonSupport.read(request.body(), Save.class); checkGroup(body.connectionId(), body.channelId(), true);
        return PluginHttpResponse.ok(knowledge.save(body, request.principal() == null ? "管理员" : String.valueOf(request.principal().userId())));
    }
    public PluginHttpResponse delete(PluginHttpRequest request) {
        knowledge.delete(query(request, "id"), longValue(request, "revision"), !"false".equals(query(request, "preventRelearn")));
        return PluginHttpResponse.noContent();
    }
    public PluginHttpResponse groupSettings(PluginHttpRequest request) { return PluginHttpResponse.ok(knowledge.settings(query(request, "connectionId"), query(request, "channelId"))); }
    public PluginHttpResponse saveGroupSettings(PluginHttpRequest request) {
        GroupSettings body = JsonSupport.read(request.body(), GroupSettings.class); checkGroup(body.connectionId(), body.channelId(), false);
        return PluginHttpResponse.ok(knowledge.settings(body));
    }
    public PluginHttpResponse extract(PluginHttpRequest request) { return PluginHttpResponse.ok(automation.extractNow(query(request, "connectionId"), query(request, "channelId"))); }
    public PluginHttpResponse status(PluginHttpRequest request) { return PluginHttpResponse.ok(automation.status(query(request, "connectionId"), query(request, "channelId"))); }
    public PluginHttpResponse trendSettings() { return PluginHttpResponse.ok(automation.trendSettings()); }
    public PluginHttpResponse saveTrendSettings(PluginHttpRequest request) { return PluginHttpResponse.ok(automation.trendSettings(JsonSupport.read(request.body(), TrendSettings.class))); }
    public PluginHttpResponse collect() { return PluginHttpResponse.ok(automation.collectNow()); }
    public PluginHttpResponse sources() { return PluginHttpResponse.ok(automation.sourceStatuses()); }
    public PluginHttpResponse connections() { return PluginHttpResponse.ok(framework.messaging().connections()); }
    public PluginHttpResponse groups(PluginHttpRequest request) { return PluginHttpResponse.ok(framework.messaging().groups(query(request, "connectionId"))); }
    public PluginHttpResponse providers() { return PluginHttpResponse.ok(framework.ai().providers()); }
    public PluginHttpResponse indexSettings() { return PluginHttpResponse.ok(indexes.settings()); }
    public PluginHttpResponse saveIndexSettings(PluginHttpRequest request) { return PluginHttpResponse.ok(indexes.settings(JsonSupport.read(request.body(), IndexSettings.class))); }
    public PluginHttpResponse indexStatus() { return PluginHttpResponse.ok(indexes.status()); }
    public PluginHttpResponse rebuildIndexes() { indexes.requestRebuild(); return PluginHttpResponse.ok(indexes.status()); }
    private void checkGroup(String connection, String channel, boolean allowPublic) {
        if (allowPublic && AiChatbotKnowledgeService.safe(connection).isEmpty() && AiChatbotKnowledgeService.safe(channel).isEmpty()) return;
        AiChatbotKnowledgeService.groupKey(connection, channel);
        if (framework.messaging().connections().stream().noneMatch(item -> connection.equals(item.id()))) throw new IllegalArgumentException("机器人连接不存在");
        if (framework.messaging().groups(connection).stream().noneMatch(item -> channel.equals(item.id()))) throw new IllegalArgumentException("群聊不存在或不可访问");
    }
    private String query(PluginHttpRequest request, String key) { var values = request.query().get(key); return values == null || values.isEmpty() ? "" : values.getFirst().strip(); }
    private int integer(PluginHttpRequest request, String key, int fallback) { String value = query(request, key); if (value.isEmpty()) return fallback; try { return Integer.parseInt(value); } catch (NumberFormatException error) { throw new IllegalArgumentException(key + "必须为整数"); } }
    private long longValue(PluginHttpRequest request, String key) { try { return Long.parseLong(query(request, key)); } catch (NumberFormatException error) { throw new IllegalArgumentException(key + "必须为整数"); } }
}
