package online.yudream.plugin.aichatbot.bootstrap;

import online.yudream.base.plugin.spi.annotation.*;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.base.plugin.spi.system.messaging.PluginInteractionFilter;
import online.yudream.plugin.aichatbot.application.service.*;
import online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotRemoteClient;
import online.yudream.plugin.aichatbot.interfaces.controller.AiChatbotController;
import online.yudream.plugin.aichatbot.interfaces.controller.AiChatbotMediaController;
import online.yudream.plugin.aichatbot.interfaces.http.AiChatbotHttpFacade;
import online.yudream.plugin.aichatbot.interfaces.http.AiChatbotMediaHttpFacade;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotCurrentUserTool;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotMediaTool;
import online.yudream.plugin.aichatbot.infrastructure.knowledge.AiChatbotKnowledgeWebClient;
import online.yudream.plugin.aichatbot.interfaces.controller.AiChatbotKnowledgeController;
import online.yudream.plugin.aichatbot.interfaces.http.AiChatbotKnowledgeHttpFacade;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotKnowledgeTool;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotHistoryTool;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotLifeStateTool;
import online.yudream.plugin.aichatbot.interfaces.controller.AiChatbotLifeStateController;
import online.yudream.plugin.aichatbot.interfaces.http.AiChatbotLifeStateHttpFacade;
import online.yudream.plugin.aichatbot.interfaces.controller.AiChatbotTriggerTraceController;
import online.yudream.plugin.aichatbot.interfaces.http.AiChatbotTriggerTraceHttpFacade;

import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@PluginSpec(code = AiChatbotPlugin.CODE, name = "ai-chatbot", version = "2.12.1", description = "共享群聊上下文、角色生活状态与自然参与。")
@PluginPermissions({@PluginPermission(code = AiChatbotPlugin.USE_PERMISSION, name = "使用 AI 群聊", module = "平台插件", description = "@机器人进行 AI 对话"), @PluginPermission(code = AiChatbotPlugin.MANAGE_PERMISSION, name = "管理 AI 群聊", module = "平台插件", description = "管理群聊机器人策略")})
@PluginFrontend(moduleName = "aiChatbot", menuTitle = "AI 群聊机器人", menuIcon = "i-ri:robot-2-line", menuSort = 65, styles = {"style.css"}, routes = {
        @PluginRoute(path = "/platform/plugins/ai-chatbot/admin/settings", name = "platform-plugin-ai-chatbot-settings", title = "群聊配置", icon = "i-ri:settings-3-line", component = "ai-chatbot/Settings", permission = AiChatbotPlugin.MANAGE_PERMISSION, sort = 10),
        @PluginRoute(path = "/platform/plugins/ai-chatbot/admin/trigger-traces", name = "platform-plugin-ai-chatbot-trigger-traces", title = "触发记录", icon = "i-ri:route-line", component = "ai-chatbot/TriggerTraces", permission = AiChatbotPlugin.MANAGE_PERMISSION, sort = 15),
        @PluginRoute(path = "/platform/plugins/ai-chatbot/admin/trigger-trace", name = "platform-plugin-ai-chatbot-trigger-trace", title = "触发详情", component = "ai-chatbot/TriggerTraceDetail", permission = AiChatbotPlugin.MANAGE_PERMISSION, hideInMenu = true),
        @PluginRoute(path = "/platform/plugins/ai-chatbot/admin/memory-profiles", name = "platform-plugin-ai-chatbot-memory-profiles", title = "记忆画像", icon = "i-ri:brain-line", component = "ai-chatbot/MemoryProfiles", permission = AiChatbotPlugin.MANAGE_PERMISSION, sort = 20),
        @PluginRoute(path = "/platform/plugins/ai-chatbot/admin/activity", name = "platform-plugin-ai-chatbot-activity", title = "用户画像", icon = "i-ri:user-heart-line", component = "ai-chatbot/UserProfileWorkbench", permission = AiChatbotPlugin.MANAGE_PERMISSION, sort = 30),
        @PluginRoute(path = "/platform/plugins/ai-chatbot/admin/stickers", name = "platform-plugin-ai-chatbot-stickers", title = "表情包库", icon = "i-ri:emotion-laugh-line", component = "ai-chatbot/Stickers", permission = AiChatbotPlugin.MANAGE_PERMISSION, sort = 40),
        @PluginRoute(path = "/platform/plugins/ai-chatbot/admin/media-settings", name = "platform-plugin-ai-chatbot-media-settings", title = "媒体设置", icon = "i-ri:image-line", component = "ai-chatbot/MediaSettings", permission = AiChatbotPlugin.MANAGE_PERMISSION, sort = 50),
        @PluginRoute(path = "/platform/plugins/ai-chatbot/admin/knowledge", name = "platform-plugin-ai-chatbot-knowledge", title = "群长期记忆", icon = "i-ri:book-2-line", component = "ai-chatbot/Knowledge", permission = AiChatbotPlugin.MANAGE_PERMISSION, sort = 60),
        @PluginRoute(path = "/platform/plugins/ai-chatbot/admin/knowledge-settings", name = "platform-plugin-ai-chatbot-knowledge-settings", title = "知识采集", icon = "i-ri:radar-line", component = "ai-chatbot/KnowledgeSettings", permission = AiChatbotPlugin.MANAGE_PERMISSION, sort = 70),
        @PluginRoute(path = "/platform/plugins/ai-chatbot/admin/life-state", name = "platform-plugin-ai-chatbot-life-state", title = "角色生活", icon = "i-ri:calendar-event-line", component = "ai-chatbot/LifeState", permission = AiChatbotPlugin.MANAGE_PERMISSION, sort = 80),
        @PluginRoute(path = "/platform/plugins/ai-chatbot/admin/life-state-settings", name = "platform-plugin-ai-chatbot-life-state-settings", title = "生活状态设置", icon = "i-ri:calendar-check-line", component = "ai-chatbot/LifeStateSettings", permission = AiChatbotPlugin.MANAGE_PERMISSION, sort = 90)
})
public class AiChatbotPlugin implements YuDreamPlugin {
    public static final String CODE = "ai-chatbot";
    public static final String USE_PERMISSION = "plugin:ai-chatbot:use";
    public static final String MANAGE_PERMISSION = "plugin:ai-chatbot:manage";
    private AiChatbotConversationService conversations;

    @Override public void onEnable(PluginContext context) {
        var policies = new AiChatbotPolicyService(context.documents());
        var modelFallback = new AiChatbotModelFallback();
        context.onDispose(modelFallback);
        var lifeState = new AiChatbotLifeStateService(context.documents(), policies, context.framework().ai(), modelFallback);
        context.onDispose(lifeState);
        var profiles = new AiChatbotMemoryProfileService(context.documents());
        var logs = new AiChatbotMessageLogService(context.documents());
        var groupContext = new AiChatbotGroupContextService(context.documents(), context.framework().ai(), policies, modelFallback);
        context.onDispose(groupContext);
        var knowledge = new AiChatbotKnowledgeService(context.documents());
        var knowledgeIndexes = new AiChatbotKnowledgeIndexService(context.documents(), knowledge, context.graph(), context.semanticMemory());
        knowledge.configureIndexes(knowledgeIndexes);
        context.onDispose(knowledgeIndexes);
        var knowledgeWeb = new AiChatbotKnowledgeWebClient();
        context.onDispose(knowledgeWeb);
        var knowledgeAutomation = new AiChatbotKnowledgeAutomation(context.documents(), knowledge, policies, context.framework().ai(), knowledgeWeb, modelFallback);
        context.onDispose(knowledgeAutomation);
        var activities = new AiChatbotActivityService(context.documents());
        var triggerTraces = new AiChatbotTriggerTraceService(context.documents());
        context.onDispose(triggerTraces);
        var analysis = new AiChatbotProfileAnalysisService(profiles, policies, context.framework().ai(), logs, modelFallback);
        var automation = new AiChatbotProfileAutomationService(profiles, policies, analysis, context.documents());
        context.onDispose(automation);
        var remote = new AiChatbotRemoteClient();
        context.onDispose(remote);
        var mediaSettings = new AiChatbotMediaSettingsService(context.documents(), context.secrets(), context.framework().ai());
        var stickers = new AiChatbotStickerService(context.documents(), context.files());
        var media = new AiChatbotMediaService(mediaSettings, policies, stickers, remote, context.framework().messagingRaw(), context.framework().ai());
        var chatModes = new AiChatbotChatModeService(context.documents());
        var imageCompletion = new online.yudream.plugin.aichatbot.application.service.AiChatbotImageCompletion(context.framework().ai());
        context.onDispose(imageCompletion);
        conversations = new AiChatbotConversationService(context, policies, profiles, logs, activities,
                new AiChatbotAgentService(context.framework().ai(), modelFallback, imageCompletion), new AiChatbotWikiService(context.framework()), analysis, media);
        conversations.configureChatModes(chatModes);
        conversations.configureMinecraftLogs(new AiChatbotMinecraftLogs(remote, context.framework().messagingRaw()));
        conversations.configureKnowledge(knowledge, knowledgeAutomation);
        conversations.configureTriggerTraces(triggerTraces);
        conversations.configureGroupContext(groupContext);
        conversations.configureLifeState(lifeState);
        context.onDispose(conversations);
        context.registerHttpController(new AiChatbotController(new AiChatbotHttpFacade(policies, profiles, activities, analysis, automation, context.framework())));
        context.registerHttpController(new AiChatbotMediaController(new AiChatbotMediaHttpFacade(mediaSettings, stickers, media, context.framework())));
        context.registerAiTool(new AiChatbotCurrentUserTool(context.framework().users()));
        context.registerAiTool(new AiChatbotMediaTool(media, false));
        context.registerAiTool(new AiChatbotMediaTool(media, true));
        context.registerAiTool(new AiChatbotKnowledgeTool(knowledge));
        context.registerAiTool(new online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotRecipeTool());
        context.registerAiTool(new AiChatbotHistoryTool(groupContext));
        context.registerAiTool(new AiChatbotLifeStateTool(lifeState));
        context.registerHttpController(new AiChatbotLifeStateController(new AiChatbotLifeStateHttpFacade(lifeState, context.framework())));
        context.registerHttpController(new AiChatbotKnowledgeController(new AiChatbotKnowledgeHttpFacade(knowledge, knowledgeAutomation, knowledgeIndexes, context.framework())));
        context.registerHttpController(new AiChatbotTriggerTraceController(new AiChatbotTriggerTraceHttpFacade(triggerTraces)));
        context.interactions().onMessage(new PluginInteractionFilter(Set.of("message_receive"), "milky", null, null), conversations::onMessage);
        var scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> { Thread thread = new Thread(runnable, "ai-chatbot-profile-analysis"); thread.setDaemon(true); return thread; });
        context.onDispose(() -> scheduler.shutdownNow());
        scheduler.scheduleWithFixedDelay(automation::tick, 60, 60, TimeUnit.SECONDS);
        var knowledgeScheduler = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("ai-chatbot-knowledge-tick").factory());
        context.onDispose(() -> knowledgeScheduler.shutdownNow());
        knowledgeScheduler.scheduleWithFixedDelay(knowledgeAutomation::tick, 60, 60, TimeUnit.SECONDS);
        knowledgeScheduler.scheduleWithFixedDelay(knowledgeIndexes::tick, 15, 60, TimeUnit.SECONDS);
        knowledgeScheduler.scheduleWithFixedDelay(triggerTraces::prune, 30, 60, TimeUnit.SECONDS);
        knowledgeScheduler.scheduleWithFixedDelay(groupContext::prune, 30, 300, TimeUnit.SECONDS);
        knowledgeScheduler.scheduleWithFixedDelay(lifeState::tick, 15, 60, TimeUnit.SECONDS);
    }

    @Override public void onDisable(PluginContext context) { if (conversations != null) conversations.close(); }

    @PluginCommand(code = "ai-chatbot.clear", command = "清空AI记忆", name = "清空 AI 记忆", description = "清空当前群内的个人 AI 对话记忆", permission = USE_PERMISSION)
    public void clear(PluginCommandContext command, PluginContext context) { conversations.clear(command); }

    @PluginCommand(code = "ai-chatbot.my-profile", command = "我的画像", name = "查看我的画像", description = "以图片形式查看机器人在本群为你生成的画像（只读）", permission = USE_PERMISSION)
    public void myProfile(PluginCommandContext command, PluginContext context) { conversations.myProfile(command); }

    @PluginCommand(code = "ai-chatbot.chat-mode", command = "AI模式", name = "选择 AI 聊天模式",
            description = "自己选择群聊、私聊或角色扮演模式，只对自己生效", allowAnonymous = true)
    public void chatMode(PluginCommandContext command, PluginContext context) { conversations.chatMode(command); }
}
