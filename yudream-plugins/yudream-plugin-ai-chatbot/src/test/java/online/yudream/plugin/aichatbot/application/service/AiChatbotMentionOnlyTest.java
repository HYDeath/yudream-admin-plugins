package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatRequest;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse;
import online.yudream.base.plugin.spi.system.ai.PluginAiService;
import online.yudream.base.plugin.spi.system.ai.PluginAiToolDescriptor;
import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.base.plugin.spi.system.messaging.*;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import online.yudream.plugin.aichatbot.infrastructure.knowledge.AiChatbotKnowledgeWebClient;
import online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotRemoteClient;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotHistoryTool;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/** 「仅 @ 时响应」：旧配置没有该字段时也生效，未 @ 的群消息不得产生任何模型调用或为 AI 保存的记录。 */
class AiChatbotMentionOnlyTest {
    private static final List<String> AI_COLLECTIONS = List.of("group-history", "group-context-state", "group-context-pages",
            "knowledge-inbox", AiChatbotMessageLogService.COLLECTION, "activity-event", "memory-profile", "profile-observation", "stickers");

    @Test void savedNaturalAndRandomPoliciesWithoutTheNewFieldStillNeedAnExplicitMention() {
        for (String mode : List.of("NATURAL", "RANDOM", "MENTION")) {
            try (var f = new Fixture()) {
                f.legacyPolicy(mode, Map.of("randomProbability", 1d));
                f.accept(official("plain", "a", "今晚谁在线", "今晚谁在线", false, List.of()));
                f.accept(official("number", "a", "482913", "482913", false, List.of()));
                f.accept(official("image", "a", "看图", "看图", false, List.of(), Map.of("images", List.of("https://cdn.example/a.png"))));
                f.accept(official("log", "a", "", "", false, List.of(),
                        Map.of("attachments", List.of(Map.of("filename", "latest.log", "url", "https://cdn.example/mc.log")))));
                f.accept(milky("milky-plain", "a", "普通发言", List.of()));
                assertEquals(0, f.modelCalls(), mode);
                assertTrue(f.sent.isEmpty(), mode);
                for (String collection : AI_COLLECTIONS) assertEquals(0, f.documents.count(collection), mode + " " + collection);
            }
        }
    }

    @Test void mentioningTheBotCallsTheModelExactlyOnceOnBothConnectionKinds() {
        for (PluginEvent event : List.of(
                official("full", "a", "你好", "<@BOT_OPENID> 你好", true, List.of("bot")),
                official("with-other", "a", "你好 <@member-b>", "<@BOT_OPENID> 你好 <@member-b>", true, List.of("member-b", "bot")),
                at("at", "a", "你好"),
                milky("milky", "a", "你好", List.of("bot")),
                milky("milky-multi", "a", "你好", List.of("member-b", "bot")))) {
            try (var f = new Fixture()) {
                f.legacyPolicy("NATURAL", Map.of());
                f.accept(event);
                assertEquals(1, f.modelCalls(), event.messageId());
                assertEquals("MENTION", f.requests.getFirst().executionContext().trigger());
                assertEquals(1, f.sent.size(), event.messageId());
            }
        }
    }

    @Test void mentioningOthersEveryoneTypingTheNameOrReplyingDoesNotCallTheModel() {
        for (PluginEvent event : List.of(
                official("other", "a", "<@member-b> 在吗", "<@member-b> 在吗", false, List.of("member-b")),
                // 宿主把别人的标签误记成机器人别名时，结构化 mentions 仍表明目标是别人。
                official("alias-poisoned", "a", "<@member-b> 在吗", "<@member-b> 在吗", true, List.of("member-b", "bot")),
                official("everyone", "a", "<@everyone> 开会", "<@everyone> 开会", true, List.of("bot")),
                at("at-everyone", "a", "<@everyone> 开会"),
                // 宿主会把手打的「@名字」也标成 mention_self，但原文没有提及标签。
                official("typed-name", "a", "在吗", "@夏萤 在吗", true, List.of("bot")),
                official("reply", "a", "接着说", "接着说", false, List.of(), Map.of(), "bot-message"),
                milky("milky-other", "a", "在吗", List.of("member-b")),
                milky("milky-all", "a", "开会", List.of("all")),
                milky("milky-typed", "a", "@夏萤 在吗", List.of()))) {
            try (var f = new Fixture()) {
                f.legacyPolicy("NATURAL", Map.of("randomProbability", 1d));
                f.accept(event);
                assertEquals(0, f.modelCalls(), event.messageId());
                assertTrue(f.sent.isEmpty(), event.messageId());
                for (String collection : AI_COLLECTIONS) assertEquals(0, f.documents.count(collection), event.messageId() + " " + collection);
            }
        }
    }

    @Test void mentionCarriesOnlyThisPlayersRecentTurnsAndNoGroupSummaryKnowledgeOrProfile() {
        try (var f = new Fixture()) {
            f.legacyPolicy("NATURAL", Map.of("personalContextLimit", 4));
            var rows = new ArrayList<Map<String, Object>>();
            rows.add(row("user", "old-chat", "a", null, false, "未提及时的旧闲聊"));
            for (int i = 0; i < 5; i++) {
                rows.add(row("user", "q" + i, "a", null, true, "提问" + i));
                rows.add(row("assistant", "r" + i, "bot", "a", false, "回答" + i));
                rows.add(row("user", "o" + i, "b", null, true, "别人的提问" + i));
                rows.add(row("assistant", "p" + i, "bot", "b", false, "给别人的回答" + i));
            }
            f.documents.save("group-history", "connection:group", Map.of("messages", rows));
            f.knowledge.learn("connection", "group");

            f.accept(official("now", "a", "继续", "<@BOT_OPENID> 继续", true, List.of("bot")));

            assertEquals(1, f.modelCalls());
            var request = f.requests.getFirst();
            String sent = request.userPrompt() + request.history();
            assertEquals(4, request.history().size());
            for (String expected : List.of("继续", "提问4", "回答4", "提问3", "回答3")) assertTrue(sent.contains(expected), expected);
            for (String leaked : List.of("未提及时的旧闲聊", "别人的提问", "给别人的回答", "提问2", "群级滚动摘要", "群内参考资料")) assertFalse(sent.contains(leaked), leaked);
            assertFalse(request.systemPrompt().contains("read_group_history"));
            assertFalse(request.executionContext().allowedToolNames().contains(AiChatbotHistoryTool.NAME));
            assertFalse(request.executionContext().allowedToolNames().contains("*"));
            assertTrue(request.executionContext().allowedToolNames().contains("wiki.search"));
            assertEquals(0, f.documents.count("group-context-state"));
            assertEquals(0, f.documents.count("knowledge-inbox"));
        }
    }

    @Test void twoPlayersMentioningInOneBatchAreBothStillVisible() {
        try (var f = new Fixture()) {
            f.legacyPolicy("MENTION", Map.of("mergeWindowMillis", 150));
            var first = f.conversations.accept(official("m1", "a", "问题甲", "<@BOT_OPENID> 问题甲", true, List.of("bot")));
            var second = f.conversations.accept(official("m2", "b", "问题乙", "<@BOT_OPENID> 问题乙", true, List.of("bot")));
            first.toCompletableFuture().join(); second.toCompletableFuture().join();
            assertEquals(1, f.modelCalls());
            assertTrue(f.requests.getFirst().userPrompt().contains("问题甲"));
            assertTrue(f.requests.getFirst().userPrompt().contains("问题乙"));
        }
    }

    @Test void chatStoredBeforeTheUpgradeIsNeverExtractedSummarizedOrProfiled() throws Exception {
        try (var f = new Fixture()) {
            f.legacyPolicy("NATURAL", Map.of("profileAutoAnalysisIntervalMinutes", 1, "profileAnalysisMessageCount", 1));
            f.knowledge.seedInbox("connection", "group", 60);
            f.knowledge.automation.tick();
            for (int i = 0; i < 80; i++) f.context.append("connection", "group", "user", "{\"messageId\":\"" + i + "\",\"content\":\"旧消息\"}");
            f.profiles.observe("connection", "group", "1", "a", "甲", "", "以前的发言", "old");
            f.profileAutomation.tick();
            Thread.sleep(300);
            assertEquals(0, f.modelCalls());
        }
    }

    @Test void fixedCommandsWorkWithoutMentioningTheBot() {
        try (var f = new Fixture()) {
            f.legacyPolicy("NATURAL", Map.of());
            f.conversations.chatMode(new PluginCommandContext(official("cmd", "a", "/AI模式 私聊", "/AI模式 私聊", false, List.of()),
                    "AI模式", List.of("私聊"), null));
            assertEquals(1, f.sent.size());
            assertEquals(0, f.modelCalls());
        }
    }

    @Test void administratorsCanTurnTheSwitchOff() {
        try (var f = new Fixture()) {
            f.legacyPolicy("RANDOM", Map.of("randomProbability", 1d, "mentionOnly", false));
            f.accept(official("plain", "a", "今晚谁在线", "今晚谁在线", false, List.of()));
            assertEquals(1, f.modelCalls());
        }
    }

    private static Map<String, Object> row(String role, String id, String sender, String recipient, boolean mention, String text) {
        var data = new LinkedHashMap<String, Object>();
        data.put("messageId", id); data.put("senderId", sender); data.put("content", text);
        if (recipient != null) data.put("recipientId", recipient); else data.put("mentionsBot", mention);
        try { return Map.of("role", role, "content", ChatbotTestSupport.JSON.writeValueAsString(data)); }
        catch (java.io.IOException error) { throw new IllegalStateException(error); }
    }
    private static PluginEvent official(String id, String user, String content, String raw, boolean mentionSelf, List<String> mentions) {
        return official(id, user, content, raw, mentionSelf, mentions, Map.of());
    }
    private static PluginEvent official(String id, String user, String content, String raw, boolean mentionSelf, List<String> mentions,
            Map<String, Object> extra) { return official(id, user, content, raw, mentionSelf, mentions, extra, null); }
    /** 与宿主归一化后的 GROUP_MESSAGE_CREATE 一致：content 已剥离机器人标签，raw_message 保留原文。 */
    private static PluginEvent official(String id, String user, String content, String raw, boolean mentionSelf, List<String> mentions,
            Map<String, Object> extra, String replyTo) {
        var data = new HashMap<String, Object>(extra);
        data.put("native_type", "GROUP_MESSAGE_CREATE"); data.put("message_scene", "group");
        data.put("mention_self", mentionSelf); data.put("raw_message", raw);
        var refs = new HashMap<String, Object>(Map.of("protocol", "official", "message_scene", "group", "mentions", mentions));
        if (mentionSelf) refs.put("mentionSelf", true);
        if (replyTo != null) refs.put("replyMessageId", replyTo);
        return new PluginEvent(id, "message_receive", "milky", user, "group", content, null, null, refs, "message_receive", data, "connection", "bot", id);
    }
    private static PluginEvent at(String id, String user, String raw) {
        return new PluginEvent(id, "message_receive", "milky", user, "group", raw, null, null,
                Map.of("protocol", "official", "message_scene", "group", "mentionSelf", true, "mentions", List.of("bot")), "message_receive",
                Map.of("native_type", "GROUP_AT_MESSAGE_CREATE", "message_scene", "group", "mention_self", true, "raw_message", raw), "connection", "bot", id);
    }
    private static PluginEvent milky(String id, String user, String content, List<String> mentions) {
        return new PluginEvent(id, "message_receive", "milky", user, "group", content, null, null,
                Map.of("mentions", mentions), "message_receive", Map.of("message_scene", "group"), "connection", "bot", id);
    }

    private static final class KnowledgeFixture implements AutoCloseable {
        final ChatbotTestSupport.Documents documents;
        final AiChatbotKnowledgeService service;
        final AiChatbotKnowledgeWebClient web = new AiChatbotKnowledgeWebClient();
        final AiChatbotKnowledgeAutomation automation;
        KnowledgeFixture(ChatbotTestSupport.Documents documents, AiChatbotPolicyService policies, PluginAiService ai, AiChatbotModelFallback models) {
            this.documents = documents; service = new AiChatbotKnowledgeService(documents);
            documents.save("knowledge-trends", "settings", Map.of("enabled", false, "sources", List.of("weibo"), "intervalHours", 6, "dailyLimit", 20));
            automation = new AiChatbotKnowledgeAutomation(documents, service, policies, ai, web, models);
        }
        void learn(String connection, String channel) {
            documents.save("knowledge-entry", "entry", new HashMap<>(Map.ofEntries(Map.entry("id", "entry"), Map.entry("connectionId", connection),
                    Map.entry("channelId", channel), Map.entry("subject", "继续"), Map.entry("kind", "人物"), Map.entry("aliases", List.of()),
                    Map.entry("relation", "说过"), Map.entry("content", "继续这个词来自旧群聊"), Map.entry("relatedSubject", ""), Map.entry("context", ""),
                    Map.entry("source", "CHAT"), Map.entry("evidence", List.of()), Map.entry("confidence", .9), Map.entry("status", "ACTIVE"),
                    Map.entry("locked", false), Map.entry("revision", 1), Map.entry("createdAt", 1), Map.entry("updatedAt", 1),
                    Map.entry("updatedBy", "AI"), Map.entry("scopeKey", AiChatbotKnowledgeService.groupKey(connection, channel)))));
        }
        /** 模拟升级前已经积压在队列里的未 @ 消息。 */
        void seedInbox(String connection, String channel, int count) {
            var rows = new ArrayList<Map<String, Object>>();
            for (int i = 0; i < count; i++) rows.add(Map.of("id", "old-" + i, "source", "a", "excerpt", "旧群聊" + i, "url", "", "occurredAt", 1L));
            documents.save("knowledge-inbox", AiChatbotKnowledgeService.groupKey(connection, channel),
                    Map.of("connectionId", connection, "channelId", channel, "messages", rows));
        }
        @Override public void close() { automation.close(); web.close(); }
    }

    private static final class Fixture implements AutoCloseable {
        final ChatbotTestSupport.Documents documents = new ChatbotTestSupport.Documents();
        final AiChatbotPolicyService policies = new AiChatbotPolicyService(documents);
        final List<PluginAiChatRequest> requests = new java.util.concurrent.CopyOnWriteArrayList<>();
        final java.util.concurrent.atomic.AtomicInteger decisions = new java.util.concurrent.atomic.AtomicInteger();
        final List<PluginMessageRequest> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        final AiChatbotModelFallback models = new AiChatbotModelFallback();
        final AiChatbotRemoteClient remote = new AiChatbotRemoteClient();
        final AiChatbotMemoryProfileService profiles = new AiChatbotMemoryProfileService(documents);
        final AiChatbotGroupContextService context;
        final AiChatbotProfileAutomationService profileAutomation;
        final KnowledgeFixture knowledge;
        final AiChatbotConversationService conversations;

        Fixture() {
            PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> switch (method) {
                case "startChat", "startAgent" -> throw new UnsupportedOperationException();
                case "decide" -> { decisions.incrementAndGet(); yield CompletableFuture.completedFuture(
                        AiChatbotParticipationServiceTest.response("JOIN", true, false, "NEUTRAL", "none")); }
                case "chat", "runAgent" -> { requests.add((PluginAiChatRequest) args[args.length - 1]);
                    yield CompletableFuture.completedFuture(new PluginAiChatResponse("好的。", List.of())); }
                case "providers", "agents" -> List.of();
                case "tools" -> List.of(tool("wiki.search"), tool(AiChatbotHistoryTool.NAME));
                default -> throw new AssertionError(method);
            });
            PluginUserProfile user = new PluginUserProfile(1L, "player", "玩家", null, null, null, null, "ACTIVE");
            FrameworkServices framework = ChatbotTestSupport.proxy(FrameworkServices.class, (method, args) -> switch (method) {
                case "users" -> ChatbotTestSupport.proxy(PluginUserService.class, (name, values) -> Optional.of(user));
                case "ai" -> ai;
                case "messaging" -> ChatbotTestSupport.proxy(PluginMessagingService.class, (name, values) -> {
                    if (!"send".equals(name)) return List.of();
                    sent.add((PluginMessageRequest) values[0]);
                    return CompletableFuture.completedFuture(new PluginMessageResult(List.of("sent"), false, false));
                });
                case "messagingRaw" -> ChatbotTestSupport.proxy(PluginMessagingRawService.class, (name, values) -> CompletableFuture.completedFuture(Map.of()));
                default -> throw new AssertionError(method);
            });
            PluginContext plugin = ChatbotTestSupport.proxy(PluginContext.class, (method, args) -> switch (method) {
                case "documents" -> documents; case "framework" -> framework; default -> throw new AssertionError(method);
            });
            var settings = new AiChatbotMediaSettingsService(documents, new ChatbotTestSupport.Secrets(), ai);
            var logs = new AiChatbotMessageLogService(documents);
            context = new AiChatbotGroupContextService(documents, ai, policies, models);
            knowledge = new KnowledgeFixture(documents, policies, ai, models);
            var analysis = new AiChatbotProfileAnalysisService(profiles, policies, ai, logs, models);
            profileAutomation = new AiChatbotProfileAutomationService(profiles, policies, analysis, documents);
            conversations = new AiChatbotConversationService(plugin, policies, profiles, logs, new AiChatbotActivityService(documents),
                    new AiChatbotAgentService(ai, models), new AiChatbotWikiService(framework), analysis,
                    new AiChatbotMediaService(settings, policies, new AiChatbotStickerService(documents, new ChatbotTestSupport.Files()), remote, null, ai), 20_000);
            conversations.configureMinecraftLogs(new AiChatbotMinecraftLogs(remote));
            conversations.configureGroupContext(context);
            conversations.configureChatModes(new AiChatbotChatModeService(documents));
            conversations.configureKnowledge(knowledge.service, knowledge.automation);
        }
        private static PluginAiToolDescriptor tool(String name) {
            return new PluginAiToolDescriptor(name, name, name, "", online.yudream.base.plugin.spi.system.ai.PluginAiToolRisk.READ, false,
                    java.util.Set.of("MENTION"), Map.of("type", "object"));
        }
        /** 直接写文档，等同升级前保存的配置：conversation 里没有 mentionOnly。 */
        void legacyPolicy(String mode, Map<String, Object> changes) {
            var conversation = new HashMap<String, Object>(Map.of("mode", mode, "mergeWindowMillis", changes.getOrDefault("mergeWindowMillis", 0),
                    "maxWaitMillis", 6000, "decisionIntervalSeconds", 12, "followUpSeconds", 90, "maxReplyMessages", 3, "replyIntervalMillis", 0, "contextCharBudget", 10000));
            if (changes.containsKey("mentionOnly")) conversation.put("mentionOnly", changes.get("mentionOnly"));
            var document = new HashMap<String, Object>(Map.of("connectionId", "connection", "channelId", "group", "enabled", true, "conversation", conversation));
            document.putAll(changes);
            documents.save("group-policy", "connection:group", document);
        }
        int modelCalls() { return requests.size() + decisions.get(); }
        void accept(PluginEvent event) { conversations.accept(event).toCompletableFuture().join(); }
        @Override public void close() { conversations.close(); profileAutomation.close(); context.close(); knowledge.close(); models.close(); remote.close(); }
    }
}
