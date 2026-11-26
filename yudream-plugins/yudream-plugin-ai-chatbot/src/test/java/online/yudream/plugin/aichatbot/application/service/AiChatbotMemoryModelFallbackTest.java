package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotKnowledge.TrendSettings;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotModelPolicy;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotModelPolicy.Model;
import online.yudream.plugin.aichatbot.infrastructure.knowledge.AiChatbotKnowledgeWebClient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AiChatbotMemoryModelFallbackTest {
    @Test void groupKnowledgeAndProfileAnalysisUseTheCheapListWithoutUsingTheChatModel() throws Exception {
        var documents = new ChatbotTestSupport.Documents();
        var policies = new AiChatbotPolicyService(documents);
        policies.save(ChatbotTestSupport.policy(Map.of(
                "chatModels", Map.of("providerCode", "expensive", "modelCode", "large"),
                "memoryModels", Map.of("providerCode", "budget", "modelCode", "small", "fallbackModels", List.of(
                        Map.of("providerCode", "budget-backup", "modelCode", "small-backup"))))));
        var calls = new CopyOnWriteArrayList<String>();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            assertEquals("chat", method);
            var request = (PluginAiChatRequest) args[0];
            assertFalse(request.toolCallingEnabled());
            calls.add(request.providerCode() + "/" + request.modelCode());
            if (request.modelCode().equals("small")) return CompletableFuture.failedFuture(new IllegalStateException("budget provider down"));
            String content = request.systemPrompt().startsWith("你是群聊用户画像分析师") ? "{\"summary\":\"喜欢 Java\"}" : "{\"entries\":[]}";
            return CompletableFuture.completedFuture(new PluginAiChatResponse(content, List.of()));
        });
        var profiles = new AiChatbotMemoryProfileService(documents);
        profiles.observe("connection", "group", "9007199254740999", "qq", "昵称", "", "我喜欢 Java");
        var knowledge = new AiChatbotKnowledgeService(documents);
        try (var router = new AiChatbotModelFallback(); var web = new AiChatbotKnowledgeWebClient();
             var automation = new AiChatbotKnowledgeAutomation(documents, knowledge, policies, ai, web, router)) {
            var analysis = new AiChatbotProfileAnalysisService(profiles, policies, ai, null, router);
            assertEquals("喜欢 Java", analysis.analyze("connection:group:9007199254740999").summary());
            automation.observe("connection", "group", "qq", "message", "本群的新知识");
            automation.extractNow("connection", "group");
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (automation.status("connection", "group").running() && System.nanoTime() < until) Thread.sleep(5);
            assertFalse(automation.status("connection", "group").running());
            assertEquals("", automation.status("connection", "group").error());
            assertEquals(0, automation.status("connection", "group").pending());
            // 管理员主动整理是明确重试，会清除本群记忆任务的冷却后重新按顺序尝试。
            assertEquals(List.of("budget/small", "budget-backup/small-backup", "budget/small", "budget-backup/small-backup"), calls);
        }
    }

    @Test void invalidKnowledgeJsonUsesTheBackupBeforeAcknowledgingMessages() throws Exception {
        var documents = new ChatbotTestSupport.Documents(); var policies = new AiChatbotPolicyService(documents);
        policies.save(ChatbotTestSupport.policy(Map.of("memoryModels", Map.of("providerCode", "p", "modelCode", "first",
                "fallbackModels", List.of(Map.of("providerCode", "q", "modelCode", "second"))))));
        var calls = new CopyOnWriteArrayList<String>();
        PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
            var request = (PluginAiChatRequest) args[0]; calls.add(request.modelCode());
            return CompletableFuture.completedFuture(new PluginAiChatResponse(request.modelCode().equals("first") ? "not json" : "{\"entries\":[]}", List.of()));
        });
        try (var web = new AiChatbotKnowledgeWebClient(); var automation = new AiChatbotKnowledgeAutomation(documents,
                new AiChatbotKnowledgeService(documents), policies, ai, web)) {
            automation.observe("connection", "group", "qq", "m", "原文"); automation.extractNow("connection", "group");
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (automation.status("connection", "group").running() && System.nanoTime() < until) Thread.sleep(5);
            assertFalse(automation.status("connection", "group").running());
            assertEquals("", automation.status("connection", "group").error());
            assertEquals(0, automation.status("connection", "group").pending());
            assertEquals(List.of("first", "second"), calls);
        }
    }

    @Test void publicTrendSettingsPreserveLegacySelectionAndPersistAnIndependentFallbackList() {
        var documents = new ChatbotTestSupport.Documents();
        documents.save("knowledge-trends", "settings", Map.of("enabled", false, "sources", List.of("weibo"), "intervalHours", 6,
                "dailyLimit", 20, "enrichWeb", true, "searchEndpoint", "", "providerCode", "old", "modelCode", "old-model"));
        try (var web = new AiChatbotKnowledgeWebClient(); var automation = new AiChatbotKnowledgeAutomation(documents,
                new AiChatbotKnowledgeService(documents), new AiChatbotPolicyService(documents), ChatbotTestSupport.ai(), web)) {
            assertEquals("old", automation.trendSettings().models().providerCode());
            var models = new AiChatbotModelPolicy("low-cost", "small", List.of(new Model("backup", "other-small")));
            automation.trendSettings(new TrendSettings(false, List.of("weibo"), 6, 20, true, "", "", "", models));
            assertEquals(models, automation.trendSettings().models());
            assertEquals("low-cost", automation.trendSettings().providerCode());
        }
    }
}
