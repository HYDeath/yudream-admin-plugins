package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatRequest;
import online.yudream.base.plugin.spi.system.ai.PluginAiChatResponse;
import online.yudream.base.plugin.spi.system.ai.PluginAiService;
import online.yudream.base.plugin.spi.system.ai.PluginAiDecisionRequest;
import online.yudream.base.plugin.spi.system.ai.PluginAiDecisionResponse;
import online.yudream.base.plugin.spi.system.messaging.*;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotRemoteClient;
import online.yudream.plugin.aichatbot.interfaces.tool.AiChatbotMediaTool;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotConversationServiceTest {
    @Test void mentionOnlySkipsOrdinaryTextImagesAndLogAttachmentsBeforeObservation() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "MENTION")));
            fixture.conversations.accept(event("ordinary", "qq-a", "普通群聊", false, Map.of())).toCompletableFuture().join();
            fixture.conversations.accept(event("image", "qq-a", "看看图片", false,
                    Map.of("images", List.of("https://cdn.example/image.png")))).toCompletableFuture().join();
            fixture.conversations.accept(event("log", "qq-a", "", false,
                    Map.of("attachments", List.of(Map.of("filename", "latest.log", "url", "https://cdn.example/mc.log"))))).toCompletableFuture().join();
            assertTrue(fixture.requests.isEmpty());
            assertTrue(fixture.sent.isEmpty());
            for (String collection : List.of("group-history", AiChatbotMessageLogService.COLLECTION, "activity-event", "memory-profile", "profile-observation", "stickers"))
                assertEquals(0, fixture.documents.count(collection), collection);
            fixture.conversations.accept(event("mention", "qq-a", "你好", true, Map.of())).toCompletableFuture().join();
            assertEquals(1, fixture.requests.size());
            assertEquals(1, fixture.sent.size());
            assertFalse(fixture.requests.getFirst().userPrompt().contains("普通群聊"));
        }
    }

    @Test void minecraftLogPathsArePrivateBothBeforeModelSubmissionAndBeforeSendingItsAnswer() {
        try (var fixture = new Fixture()) {
            fixture.logText += "GameDir: C:\\Users\\PrivateAlice\\AppData\\Roaming\\.minecraft\\mods\\bad.jar\n";
            fixture.answer = "判断：依赖缺失。证据：E:\\PrivateBob\\Minecraft\\mods\\bad.jar。建议：核对依赖。";
            fixture.conversations.accept(event("private-log", "qq-a", "目录在 D:\\PrivateCaption\\.minecraft\\logs\\latest.log", true,
                    Map.of("attachments", List.of(Map.of("filename", "latest.log", "url", "https://cdn.example/mc.log"))))).toCompletableFuture().join();
            assertEquals(1, fixture.requests.size()); assertEquals(1, fixture.sent.size());
            String input = fixture.requests.getFirst().userPrompt();
            String answer = fixture.sent.getFirst().content().content();
            for (String secret : List.of("PrivateAlice", "PrivateCaption", "C:", "D:")) assertFalse(input.contains(secret), secret);
            assertFalse(answer.contains("PrivateBob")); assertFalse(answer.contains("E:"));
            assertTrue(input.contains(".minecraft\\mods\\bad.jar")); assertTrue(input.contains(".minecraft\\logs\\latest.log"));
            assertTrue(answer.contains("Minecraft\\mods\\bad.jar"));
        }
    }
    @Test void minecraftLogAttachmentsUseReadOnlyAnalysisWithoutChatHistoryOrAgentTools() {
        for (String filename : List.of("crash-2026-11-18_17.59.35-client.txt", "latest.log", "hs_err_pid84844.log")) {
            try (var fixture = new Fixture()) {
                fixture.answer = "判断：模组依赖缺失。\n关键证据：日志L3的异常链。\n建议排查：核对整合包对应版本的依赖。";
                var message = event("mc-log", "qq-a", "", false, Map.of("attachments", List.of(Map.of(
                        "filename", filename, "url", "https://cdn.example/mc.log"))));
                fixture.conversations.accept(message).toCompletableFuture().join();
                assertEquals(1, fixture.requests.size()); assertEquals(1, fixture.sent.size());
                var request = fixture.requests.getFirst();
                assertEquals("MINECRAFT_LOG", request.executionContext().trigger());
                assertFalse(request.toolCallingEnabled()); assertTrue(request.executionContext().allowedToolNames().isEmpty());
                assertTrue(request.executionContext().permissions().isEmpty()); assertTrue(request.history().isEmpty());
                assertTrue(request.imageDataUrls().isEmpty()); assertEquals(0, fixture.agentRuns);
                assertTrue(request.userPrompt().contains(filename)); assertTrue(request.userPrompt().contains("L3:"));
                assertTrue(fixture.sent.getFirst().content().attachments().isEmpty());
            }
        }
    }

    @Test void nonMinecraftLatestAndGenericJavaCrashLogsStaySilentEvenWhenMentioned() {
        for (String filename : List.of("latest.log", "hs_err_pid84844.log", "crash-2026-11-18_17.59.35-client.txt")) {
            try (var fixture = new Fixture()) {
                fixture.logText = "# A fatal error has been detected by the Java Runtime Environment:\n# SIGSEGV\nCommand Line: com.example.billing.Main\n";
                fixture.conversations.accept(event("other-log", "qq-a", "请分析这个崩溃日志", true, Map.of("attachments", List.of(Map.of(
                        "filename", filename, "url", "https://cdn.example/other.log"))))).toCompletableFuture().join();
                assertTrue(fixture.requests.isEmpty()); assertTrue(fixture.sent.isEmpty());
                assertTrue(fixture.assessments.isEmpty()); assertEquals(1, fixture.logDownloads);
            }
        }
    }

    @Test void pastedNonMinecraftLogsAreNotPassedToNormalConversation() {
        try (var fixture = new Fixture()) {
            fixture.conversations.accept(event("python-log", "qq-a", "Traceback (most recent call last):\n  File \"service.py\", line 200, in main\nRuntimeError: database unavailable\n", true, Map.of())).toCompletableFuture().join();
            assertTrue(fixture.requests.isEmpty()); assertTrue(fixture.sent.isEmpty()); assertEquals(0, fixture.logDownloads);
        }
    }

    @Test void minecraftLogAnalysisHonorsGroupAndUnboundAccessSettingsBeforeDownloading() {
        for (var policy : List.of(Map.<String,Object>of("chatEnabled", false), Map.<String,Object>of("allowUnboundReplies", false))) {
            try (var fixture = new Fixture()) {
                fixture.policy(policy);
                fixture.conversations.accept(event("disabled-log", "qq-a", "分析Minecraft日志", true, Map.of("attachments", List.of(Map.of(
                        "filename", "latest.log", "url", "https://cdn.example/mc.log"))))).toCompletableFuture().join();
                assertTrue(fixture.requests.isEmpty()); assertTrue(fixture.sent.isEmpty()); assertEquals(0, fixture.logDownloads);
            }
        }
    }
    @Test void completedImageDeliversExactlyOneAttachmentWithoutCancellingTheHostRun() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("groupToolOpenAccess", true));
            fixture.persistentImages = true;
            fixture.toolResults = List.of(new online.yudream.base.plugin.spi.system.ai.PluginAiToolResult("generate", "图片已生成", Map.of(
                    "providerCode", "image-provider", "modelCode", "image-model", "imageIndex", 100001,
                    "hits", List.of(Map.of("images", List.of(Map.of("index", 100001, "url", "/api/files/123/content")))))));
            var host = CompletableFuture.completedFuture(new PluginAiChatResponse(
                    "{\"messages\":[\"图片已生成。[[wiki-image:100001]]\"]}", fixture.toolResults, "saved-image-run", "COMPLETED"));
            fixture.pendingAnswer = host;
            fixture.conversations.accept(event("saved-image", "qq-a", "画一只蓝色兔子", true, Map.of()))
                    .toCompletableFuture().get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, fixture.requests.size());
            assertEquals(1, fixture.sent.size());
            var message = fixture.sent.getFirst().content();
            assertEquals(1, message.attachments().size());
            assertTrue(message.attachments().getFirst().url().startsWith("base64://"));
            assertFalse(message.content().contains("超时"));
            assertFalse(host.isCancelled());
        }
    }
    @Test void imageRefusalOverridesModelExplanationsAndNeverSendsExtraPictures() {
        try(var fixture=new Fixture()) {
            fixture.answer="因为某种规则所以不能生成，我可以换成其他人物。";
            fixture.toolResults=List.of(new online.yudream.base.plugin.spi.system.ai.PluginAiToolResult("blocked","禁止生成此类图片",Map.of("imageGenerationBlocked",true)));
            fixture.conversations.accept(event("blocked-image","qq-a","生成一张图片",true,Map.of())).toCompletableFuture().join();
            assertEquals(1,fixture.sent.size());
            assertTrue(fixture.sent.getFirst().content().content().endsWith("禁止生成此类图片"));
            assertFalse(fixture.sent.getFirst().content().content().contains("因为"));
            assertTrue(fixture.sent.getFirst().content().attachments().isEmpty());
        }
    }
    @Test void drawingReferencesAreActualAttachmentsEvenWhenStickerVisionIsOff() {
        try(var fixture=new Fixture()) {
            fixture.policy(Map.of("groupToolOpenAccess",true));
            var attachment=Map.<String,Object>of("segments",List.of(Map.of("type","image","data",Map.of("url","https://cdn.example/reference.png"))));
            fixture.conversations.accept(event("reference","qq-a","根据参考图画一只兔子",true,attachment)).toCompletableFuture().join();
            var request=fixture.requests.getLast();
            assertEquals(1,request.imageDataUrls().size());
            assertTrue(request.imageDataUrls().getFirst().startsWith("data:image/png;base64,"));
            assertTrue(request.executionContext().allowedToolNames().contains("image.generate"));
            assertEquals(1,fixture.imageDownloads);
        }
    }
    @Test void followupDescriptionsKeepDrawingToolAvailableWithoutRepeatingMagicKeywords() {
        try(var fixture=new Fixture()) {
            fixture.policy(Map.of("groupToolOpenAccess",true));
            fixture.conversations.accept(event("followup","qq-a","国风男主，蓝白配色",true,Map.of())).toCompletableFuture().join();
            assertTrue(fixture.requests.getLast().executionContext().allowedToolNames().contains("image.generate"));
        }
    }
    @Test void bilibiliQuestionsCannotFallbackToGenericWebFetchOrSearch() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("groupToolOpenAccess", true));
            fixture.conversations.accept(event("bili", "qq-a", "搜索B站的UP主", true, Map.of())).toCompletableFuture().join();
            var tools=fixture.requests.getLast().executionContext().allowedToolNames();
            assertTrue(tools.contains("web.bilibili"));
            assertFalse(tools.contains("web.search"));assertFalse(tools.contains("web.fetch"));
        }
    }
    @Test void drawingRequestsExposeDedicatedToolAndKeepPublicToolGate() {
        for (boolean bound : List.of(false, true)) {
            try (var fixture = new Fixture()) {
                fixture.policy(Map.of("groupToolOpenAccess", true));
                if (bound) fixture.trustedSender.set(new PluginUserProfile(123L, "bound", "群友", null, null, null, "", "ACTIVE"));
                fixture.conversations.accept(event("draw", "qq-a", "请帮我画兔子，生成一张图片", true, Map.of())).toCompletableFuture().join();
                assertTrue(fixture.requests.getLast().executionContext().allowedToolNames().contains("image.generate"));
            }
        }
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("groupToolOpenAccess", false));
            fixture.conversations.accept(event("draw-closed", "qq-a", "生图：一只兔子", true, Map.of())).toCompletableFuture().join();
            assertFalse(fixture.requests.getLast().executionContext().allowedToolNames().contains("image.generate"));
        }
    }
    @Test void unboundModeSelectionIsSavedAndOfficialCardUsesCallbackButtons() {
        try (var fixture = new Fixture()) {
            var modes = new AiChatbotChatModeService(fixture.documents);
            fixture.conversations.configureChatModes(modes);
            var source = new PluginEvent("mode", "message_receive", "milky", "qq-guest", "group", "/AI模式 私聊", null, null,
                    Map.of("protocol", "official", "mentions", List.of("bot")), "message_receive", Map.of(), "connection", "bot", "mode");
            fixture.conversations.chatMode(new online.yudream.base.plugin.spi.system.command.PluginCommandContext(source, "AI模式", List.of("私聊"), null));
            assertEquals("PRIVATE", modes.effectiveForPlayer("connection", "group", "qq-guest", null));
            assertTrue(fixture.sent.getLast().content().content().contains("当前：**私聊模式**"));
            assertTrue(fixture.sent.getLast().content().buttons().stream().allMatch(button -> !button.enter()));
        }
    }
    @Test void protectedMessagesNeverTriggerDecisionChatVisionOrChatMemory() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "protection", Map.of(
                    "enabled", true, "protectGroupOwner", true, "keywords", List.of("保护称呼"), "ownerUserIds", List.of("owner-id")))));
            fixture.conversations.accept(event("protected", "qq-a", "评价保护称呼", true, Map.of())).toCompletableFuture().join();
            assertTrue(fixture.requests.isEmpty());
            assertTrue(fixture.decisions.isEmpty());
            assertTrue(fixture.imageRequests.isEmpty());
            assertTrue(fixture.sent.isEmpty());
            assertTrue(fixture.documents.findById("group-history", "connection:group").isEmpty());
        }
    }
    @Test void productionUsesArchivedOriginalsAndSummaryButSandboxCannotReadOrWriteThem() throws Exception {
        try (var fixture = new Fixture(); var groupContext = new AiChatbotGroupContextService(fixture.documents, ChatbotTestSupport.ai(), fixture.policies)) {
            fixture.conversations.configureGroupContext(groupContext);
            fixture.conversations.accept(event("archive-long", "qq-a", "原文细节".repeat(2000), false, Map.of())).toCompletableFuture().join();
            var archive = ChatbotTestSupport.JSON.valueToTree(groupContext.history("connection", "group", "", "", 1));
            assertTrue(archive.path("items").get(0).path("message").path("truncated").asBoolean());
            var page = ChatbotTestSupport.JSON.valueToTree(fixture.documents.findAll(AiChatbotGroupContextService.PAGES, 1, 10).getFirst());
            assertEquals(8000, ChatbotTestSupport.JSON.readTree(page.path("messages").get(0).path("content").asText()).path("content").asText().length());
            var state = new java.util.LinkedHashMap<>(fixture.documents.findAll(AiChatbotGroupContextService.STATES, 1, 10).getFirst());
            state.put("summary", "只有生产摘要包含的标记-空岛计划"); state.put("summaryAt", Long.toString(System.currentTimeMillis()));
            fixture.documents.save(AiChatbotGroupContextService.STATES, String.valueOf(state.get("id")), state);
            fixture.conversations.accept(event("archive-mention", "qq-a", "刚才的计划怎么安排", true, Map.of())).toCompletableFuture().join();
            assertTrue(fixture.requests.getLast().userPrompt().contains("只有生产摘要包含的标记"));
            assertTrue(fixture.requests.getLast().executionContext().allowedToolNames().contains("ai_chatbot.read_group_history"));
            long pages = fixture.documents.count(AiChatbotGroupContextService.PAGES);
            var beforeSandbox = fixture.documents.findAll(AiChatbotGroupContextService.STATES, 1, 10).toString();
            fixture.trustedSender.set(new PluginUserProfile(123L, "bound", "甲", null, null, null, "", "ACTIVE"));
            var sandbox = new PluginEvent("archive-sandbox", "message_receive", "milky", "qq-a", "group", "还记得刚才吗", null, null,
                    Map.of("mentions", List.of("bot"), "sandboxSessionId", "same-connection-session", "sandboxPolicyConnectionId", "connection"),
                    "message_receive", Map.of(), "connection", "bot", "archive-sandbox");
            fixture.conversations.accept(sandbox).toCompletableFuture().join();
            assertFalse(fixture.requests.getLast().userPrompt().contains("只有生产摘要包含的标记"));
            assertFalse(fixture.requests.getLast().executionContext().allowedToolNames().contains("ai_chatbot.read_group_history"));
            assertFalse(fixture.requests.getLast().executionContext().allowedToolNames().contains("*"));
            assertEquals(beforeSandbox, fixture.documents.findAll(AiChatbotGroupContextService.STATES, 1, 10).toString());
            assertEquals(pages, fixture.documents.count(AiChatbotGroupContextService.PAGES));
        }
    }

    @Test void timeoutIsRecordedImmediatelyAndExplicitMentionGetsFeedbackNotLateAnswer() throws Exception {
        try (var fixture = new Fixture(200)) {
            var answer = new CompletableFuture<PluginAiChatResponse>();
            fixture.pendingAnswer = answer;
            var accepted = fixture.conversations.accept(event("timeout-mention", "qq-a", "空岛周目继承怎么算", true, Map.of())).toCompletableFuture();
            assertThrows(java.util.concurrent.ExecutionException.class, () -> accepted.get(2, java.util.concurrent.TimeUnit.SECONDS));
            var row = fixture.traces.page("", "", "MENTION", "FAILED", "", null, null, 1, 10).items().getFirst();
            assertEquals("TURN_TIMEOUT", row.reason());
            assertTrue(fixture.traces.detail(row.id()).stages().stream().anyMatch(stage -> stage.code().equals("timeout")));
            assertEquals(1, fixture.sent.size());
            assertTrue(fixture.sent.getFirst().content().content().contains("超时"));
            answer.complete(new PluginAiChatResponse("迟到的生成内容", List.of()));
            assertEquals(1, fixture.sent.size());
            assertEquals("TURN_TIMEOUT", fixture.traces.detail(row.id()).summary().reason());
        }
    }

    @Test void naturalTimeoutStaysSilentAndDoesNotBecomeCancelledWhenResultArrives() throws Exception {
        try (var fixture = new Fixture(200)) {
            fixture.policy(Map.of("randomProbability", 1d));
            var answer = new CompletableFuture<PluginAiChatResponse>();
            fixture.pendingAnswer = answer;
            var accepted = fixture.conversations.accept(event("timeout-natural", "qq-a", "分享一个游戏新发现", false, Map.of())).toCompletableFuture();
            assertThrows(java.util.concurrent.ExecutionException.class, () -> accepted.get(2, java.util.concurrent.TimeUnit.SECONDS));
            answer.complete(new PluginAiChatResponse("迟到的插话", List.of()));
            assertTrue(fixture.sent.isEmpty());
            assertEquals("TURN_TIMEOUT", fixture.traces.page("", "", "", "FAILED", "", null, null, 1, 10).items().getFirst().reason());
        }
    }

    @Test void jevOutageFallsBackThenGeneratesAndRecordsActualSimulatedDelivery() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "providerCode", "group-chat", "modelCode", "body",
                    "participation", Map.of("providerUsage", "decision", "providerCode", "jev", "modelCode", "jev-latest"))));
            fixture.pendingAssessment = CompletableFuture.failedFuture(new IllegalStateException("Jev 判断请求失败（HTTP 502）：上游 HTTP 451：服务不支持当前地区，请联系端点服务商确认可用区域"));
            fixture.conversations.accept(event("fallback-ok", "qq-a", "Minecraft新话题", false, Map.of())).toCompletableFuture().join();
            assertEquals(1, fixture.assessments.size()); assertEquals(1, fixture.fallbacks.size());
            assertEquals("chat", fixture.fallbacks.getFirst().providerUsage());
            assertEquals("group-chat", fixture.fallbacks.getFirst().providerCode());
            assertEquals(1, fixture.requests.size()); assertEquals(1, fixture.sent.size());
            var row = fixture.traces.page("", "", "", "REPLIED", "", null, null, 1, 10).items().getFirst();
            assertEquals(1, row.sentMessages()); assertEquals("", row.error());
            var stages = fixture.traces.detail(row.id()).stages();
            assertTrue(stages.stream().anyMatch(stage -> stage.code().equals("decision_fallback_start") && stage.data().get("fallbackReason").toString().contains("502")));
            assertTrue(stages.toString().contains("451")); assertTrue(stages.toString().contains("服务不支持当前地区"));
            assertTrue(stages.stream().anyMatch(stage -> stage.code().equals("decision_fallback_success")));
            assertTrue(stages.stream().anyMatch(stage -> stage.code().equals("decision") && Boolean.TRUE.equals(stage.data().get("fallback"))));
            assertTrue(stages.stream().anyMatch(stage -> stage.code().equals("delivery")));
        }
    }

    @Test void failureOfBothJudgementModelsRemainsFailedWithBothErrorsVisible() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "participation",
                    Map.of("providerUsage", "decision", "providerCode", "jev", "modelCode", "jev-latest"))));
            fixture.pendingAssessment = CompletableFuture.failedFuture(new IllegalStateException("Jev 判断请求失败（HTTP 503）"));
            fixture.pendingFallback = CompletableFuture.failedFuture(new IllegalStateException("回退聊天端点也不可用"));
            fixture.conversations.accept(event("fallback-error", "qq-a", "新话题", false, Map.of())).toCompletableFuture().join();
            var row = fixture.traces.page("", "", "", "FAILED", "", null, null, 1, 10).items().getFirst();
            assertEquals("DECISION_ERROR", row.reason()); assertTrue(row.error().contains("回退聊天端点也不可用"));
            assertTrue(fixture.requests.isEmpty()); assertTrue(fixture.sent.isEmpty());
            String stages = fixture.traces.detail(row.id()).stages().toString();
            assertTrue(stages.contains("503")); assertTrue(stages.contains("decision_fallback_error")); assertTrue(stages.contains("回退聊天端点也不可用"));
            assertEquals(1, fixture.fallbacks.size());
        }
    }

    @Test void traceDistinguishesJevFailureFromAChoiceToStaySilent() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL")));
            fixture.pendingAssessment = CompletableFuture.failedFuture(new IllegalStateException("Jev 判断请求失败（HTTP 502）"));
            fixture.conversations.accept(event("jev-error", "qq-a", "能不能帮我找找ae2的mcmod地址", false, Map.of())).toCompletableFuture().join();
            var row = fixture.traces.page("connection", "group", "CHAT", "FAILED", "", null, null, 1, 10).items().getFirst();
            assertEquals("DECISION_ERROR", row.reason()); assertTrue(row.error().contains("502"));
            assertTrue(fixture.requests.isEmpty()); assertTrue(fixture.sent.isEmpty());
            var detail = fixture.traces.detail(row.id());
            assertTrue(detail.context().stream().anyMatch(message -> message.content().contains("ae2")));
            assertTrue(detail.stages().stream().anyMatch(stage -> stage.code().equals("decision_start")));
        }
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL")));
            fixture.pendingAssessment = CompletableFuture.completedFuture(AiChatbotParticipationServiceTest.response("LISTEN", false, false, "NEUTRAL", "none"));
            fixture.conversations.accept(event("listen", "qq-a", "聊得差不多了", false, Map.of())).toCompletableFuture().join();
            var row = fixture.traces.page("", "", "", "SKIPPED", "", null, null, 1, 10).items().getFirst();
            assertEquals("LISTEN_OR_LEAVE", row.reason()); assertEquals("", row.error());
            assertTrue(fixture.requests.isEmpty());
            var decision = fixture.traces.detail(row.id()).stages().stream().filter(stage -> stage.code().equals("decision")).findFirst().orElseThrow();
            assertEquals("LISTEN", decision.data().get("action"));
            assertEquals("NOT_REACHED", decision.data().get("samplingStatus"));
            assertFalse(decision.data().containsKey("probability"), "未抽样不能显示成抽样概率为零");
        }
    }

    @Test void ordinaryProbabilityHitGeneratesAndSendsWithoutAnotherParticipationJudgement() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "participation",
                    Map.of("probabilityMin", 1d, "probabilityMax", 1d))));
            fixture.pendingAssessment = CompletableFuture.completedFuture(AiChatbotParticipationServiceTest.response("JOIN", false, false, "NEUTRAL", "none"));
            fixture.answer = "这下可以好好休息一下啦。";
            fixture.conversations.accept(event("ordinary-hit", "qq-a", "今天终于忙完了", false, Map.of())).toCompletableFuture().join();
            assertEquals(1, fixture.assessments.size());
            assertTrue(fixture.decisions.isEmpty(), "上下文未变化时不重复判断是否参与");
            assertEquals(1, fixture.requests.size()); assertEquals(1, fixture.sent.size());
            var row = fixture.traces.page("", "", "", "REPLIED", "", null, null, 1, 10).items().getFirst();
            var stages = fixture.traces.detail(row.id()).stages();
            var decision = stages.stream().filter(stage -> stage.code().equals("decision")).findFirst().orElseThrow();
            assertEquals("RANDOM_HIT", decision.data().get("samplingStatus"));
            assertEquals(1d, decision.data().get("probability"));
            assertTrue(stages.stream().noneMatch(stage -> stage.code().startsWith("draft_check")));
            assertTrue(stages.stream().anyMatch(stage -> stage.code().equals("delivery")));
        }
    }

    @Test void traceRecordsToolsAndActualPartialDeliveryRatherThanTheDraftCount() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("hourlyReplyLimit", 1));
            fixture.answer = "{\"messages\":[\"第一句\",\"第二句\\n第二行\"]}";
            fixture.toolResults = List.of(new online.yudream.base.plugin.spi.system.ai.PluginAiToolResult("web.search", "已找到结果", Map.of("private", "not-for-trace")));
            fixture.conversations.accept(event("partial", "qq", "帮我看看", true, Map.of())).toCompletableFuture().join();
            var row = fixture.traces.page("", "", "", "PARTIAL", "", null, null, 1, 10).items().getFirst();
            assertEquals(1, row.sentMessages());
            var detail = fixture.traces.detail(row.id());
            assertEquals(1, detail.stages().stream().filter(stage -> stage.code().equals("delivery")).count());
            assertTrue(detail.stages().stream().anyMatch(stage -> stage.code().equals("agent_result") && stage.data().toString().contains("web.search")));
            assertFalse(detail.toString().contains("not-for-trace"));
        }
    }

    @Test void traceRecordsChatDisabledAndRandomMissWithoutCallingTheModel() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("chatEnabled", false));
            fixture.conversations.accept(event("chat-disabled", "qq", "你好", true, Map.of())).toCompletableFuture().join();
            assertEquals("CHAT_DISABLED", fixture.traces.page("", "", "", "BLOCKED", "", null, null, 1, 10).items().getFirst().reason());
            fixture.policy(Map.of("randomProbability", 0d));
            fixture.conversations.accept(event("random-miss", "qq", "你好", false, Map.of())).toCompletableFuture().join();
            assertEquals("PROBABILITY_MISS", fixture.traces.page("", "", "RANDOM", "SKIPPED", "", null, null, 1, 10).items().getFirst().reason());
            assertTrue(fixture.requests.isEmpty()); assertTrue(fixture.assessments.isEmpty());
        }
    }
    @Test void naturalChatAssessesMergedOpportunitiesWithASeparateDecisionModel() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("randomProbability", 0d, "conversation", Map.of("mode", "NATURAL", "mergeWindowMillis", 100)));
            fixture.answer = "[[NO_REPLY]]";
            fixture.conversations.accept(event("observe", "qq-a", "刚到家", false, Map.of())).toCompletableFuture().join();
            assertTrue(fixture.sent.isEmpty());
            fixture.answer = "{\"messages\":[\"这下可以放松一下了\"]}";
            var second = fixture.conversations.accept(event("next-a", "qq-b", "今天终于忙完了", false, Map.of()));
            var third = fixture.conversations.accept(event("next-b", "qq-c", "是啊终于周末了", false, Map.of()));
            CompletableFuture.allOf(second.toCompletableFuture(), third.toCompletableFuture()).get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(2, fixture.requests.size()); assertEquals(2, fixture.assessments.size()); assertTrue(fixture.decisions.isEmpty());
            assertEquals(1, fixture.sent.size());
            assertTrue(fixture.requests.getLast().userPrompt().contains("今天终于忙完了"));
            assertTrue(fixture.requests.getLast().userPrompt().contains("终于周末了"));
            assertTrue(fixture.requests.getLast().systemPrompt().contains("不需要等待求助或 @"));
        }
    }
    @Test void disabledChatSuppressesEveryModeIncludingBindingAndToolPromptsButKeepsObservation() {
        for (String mode : List.of("NATURAL", "RANDOM", "MENTION")) {
            for (boolean bound : List.of(false, true)) try (var fixture = new Fixture()) {
                fixture.policy(Map.of("chatEnabled", false, "randomProbability", 1d,
                        "allowUnboundReplies", bound, "conversation", Map.of("mode", mode)));
                if (bound) fixture.trustedSender.set(new PluginUserProfile(123L, "bound", "群友", null, null, null, "", "ACTIVE"));
                fixture.conversations.accept(event("off-auto", "qq-a", "今天想聊聊服务器", false, Map.of())).toCompletableFuture().join();
                fixture.conversations.accept(event("off-mention", "qq-a", "你好", true, Map.of())).toCompletableFuture().join();
                fixture.conversations.accept(event("off-tools", "qq-a", "你有哪些工具", true, Map.of())).toCompletableFuture().join();
                assertTrue(fixture.decisions.isEmpty()); assertTrue(fixture.requests.isEmpty()); assertTrue(fixture.sent.isEmpty());
                assertEquals("MENTION".equals(mode) ? 2 : 3, fixture.documents.count(AiChatbotMessageLogService.COLLECTION));
                assertEquals(!"MENTION".equals(mode), fixture.documents.findById("group-history", "connection:group").orElseThrow().toString().contains("今天想聊聊服务器"));
                assertTrue(fixture.documents.findById("reply-state", "connection:group").isEmpty());
                assertEquals(bound ? 1 : 0, fixture.documents.count("memory-profile"));
            }
        }
    }

    @Test void disabledChatStillCollectsImagesAndGroupKnowledgeAndCanResumeWithObservedContext() {
        try (var fixture = new Fixture(); var web = new online.yudream.plugin.aichatbot.infrastructure.knowledge.AiChatbotKnowledgeWebClient()) {
            var knowledge = new AiChatbotKnowledgeService(fixture.documents);
            try (var automation = new AiChatbotKnowledgeAutomation(fixture.documents, knowledge, fixture.policies,
                    ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> { throw new AssertionError("不应调用知识提取 AI"); }), web)) {
                fixture.conversations.configureKnowledge(knowledge, automation);
                fixture.enableVision(); fixture.policy(Map.of("chatEnabled", false));
                fixture.conversations.accept(event("off-image", "qq-a", "这是周末活动的蓝色笑脸", true,
                        Map.of("segments", List.of(Map.of("type", "image", "data", Map.of("url", "https://cdn.example/image.png"))))))
                        .toCompletableFuture().join();
                assertEquals(1, fixture.imageDownloads); assertEquals(1, fixture.imageRequests.size());
                assertEquals(1, fixture.stickers.page("", "", "", 1, 10).total());
                assertEquals(1, automation.status("connection", "group").pending());
                assertTrue(fixture.requests.isEmpty()); assertTrue(fixture.decisions.isEmpty()); assertTrue(fixture.sent.isEmpty());
                fixture.policy(Map.of("chatEnabled", true));
                fixture.conversations.accept(event("on-again", "qq-b", "刚才在聊什么", true, Map.of())).toCompletableFuture().join();
                assertEquals(1, fixture.sent.size());
                assertTrue(fixture.requests.getFirst().history().toString().contains("周末活动"));
            }
        }
    }

    @Test void chatSwitchAffectsOnlyTheSelectedConnectionAndGroup() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("chatEnabled", false));
            fixture.policies.save(ChatbotTestSupport.policy(Map.of("channelId", "other", "chatEnabled", true)));
            fixture.policies.save(ChatbotTestSupport.policy(Map.of("connectionId", "other", "chatEnabled", true)));
            fixture.conversations.accept(event("off", "qq", "你好", true, Map.of())).toCompletableFuture().join();
            for (boolean otherConnection : List.of(false, true)) {
                var message = new PluginEvent("other-" + otherConnection, "message_receive", "milky", "qq",
                        otherConnection ? "group" : "other", "你好", null, null, Map.of("mentions", List.of("bot")),
                        "message_receive", Map.of(), otherConnection ? "other" : "connection", "bot", "other-" + otherConnection);
                fixture.conversations.accept(message).toCompletableFuture().join();
            }
            assertEquals(2, fixture.sent.size());
            assertTrue(fixture.sent.stream().noneMatch(message -> "connection".equals(message.connectionId()) && "group".equals(message.channelId())));
        }
    }

    @Test void turningChatOffWhileMessagesAreMergingPreventsTheQueuedTurn() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "mergeWindowMillis", 500)));
            var running = fixture.conversations.accept(event("queued", "qq", "聊两句", true, Map.of()));
            await(() -> fixture.documents.findById("group-history", "connection:group").isPresent());
            fixture.policy(Map.of("chatEnabled", false));
            running.toCompletableFuture().get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(fixture.decisions.isEmpty()); assertTrue(fixture.requests.isEmpty()); assertTrue(fixture.sent.isEmpty());
        }
    }

    @Test void turningChatOffDuringDraftRecheckPreventsSending() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "decisionIntervalSeconds", 1)));
            var answer = new CompletableFuture<PluginAiChatResponse>(); fixture.pendingAnswer = answer;
            var decision = new CompletableFuture<PluginAiDecisionResponse>(); fixture.pendingDecision = decision;
            var running = fixture.conversations.accept(event("deciding", "qq", "今天一起去爬山", false, Map.of()));
            await(() -> fixture.requests.size() == 1);
            var next = fixture.conversations.accept(event("new-context", "qq-b", "我也想去", false, Map.of()));
            await(() -> fixture.documents.findById("group-history", "connection:group").orElseThrow().toString().contains("我也想去"));
            answer.complete(new PluginAiChatResponse("一起去吧", List.of()));
            await(() -> fixture.decisions.size() == 1);
            fixture.policy(Map.of("chatEnabled", false, "conversation", Map.of("mode", "NATURAL")));
            decision.complete(freshResponse(true));
            CompletableFuture.allOf(running.toCompletableFuture(), next.toCompletableFuture()).get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, fixture.requests.size()); assertTrue(fixture.sent.isEmpty());
        }
    }

    @Test void turningChatOffDuringGenerationSuppressesLateAnswersAndErrors() throws Exception {
        for (boolean failure : List.of(false, true)) try (var fixture = new Fixture()) {
            var answer = new CompletableFuture<PluginAiChatResponse>(); fixture.pendingAnswer = answer;
            var running = fixture.conversations.accept(event("generating", "qq", "聊两句", true, Map.of()));
            await(() -> fixture.requests.size() == 1);
            fixture.policy(Map.of("chatEnabled", false));
            if (failure) answer.completeExceptionally(new IllegalStateException("模型暂时不可用"));
            else answer.complete(new PluginAiChatResponse("不能迟到发出", List.of()));
            running.toCompletableFuture().get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(fixture.sent.isEmpty());
            assertTrue(fixture.documents.findById("reply-state", "connection:group").isEmpty());
        }
    }

    @Test void turningChatOffAfterFirstSendStopsRemainingMessages() throws Exception {
        try (var fixture = new Fixture()) {
            var receipt = new CompletableFuture<PluginMessageResult>(); fixture.sendResult = receipt;
            fixture.answer = "{\"messages\":[\"第一条\\n第一段补充\",\"后续不能发\"]}";
            var running = fixture.conversations.accept(event("sending", "qq", "聊两句", true, Map.of()));
            await(() -> fixture.sent.size() == 1);
            fixture.policy(Map.of("chatEnabled", false));
            receipt.complete(new PluginMessageResult(List.of("first"), false, false));
            running.toCompletableFuture().get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, fixture.sent.size());
            assertEquals(1L, fixture.documents.findById("reply-state", "connection:group").orElseThrow().get("replies"));
            assertFalse(fixture.documents.findById("group-history", "connection:group").orElseThrow().toString().contains("后续不能发"));
        }
    }

    @Test void unboundNaturalChatSeesOtherMembersAndHasNoPrivateToolsOrPersonalMemory() {
        try (var fixture = new Fixture()) {
            fixture.conversations.accept(event("context", "qq-b", "周末去爬山吧", false, Map.of())).toCompletableFuture().join();
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "decisionIntervalSeconds", 1), "randomToolCallingEnabled", false));
            fixture.conversations.accept(event("1", "qq-a", "那几点出发？", false, Map.of())).toCompletableFuture().join();
            assertEquals(1, fixture.requests.size());
            assertEquals(1, fixture.assessments.size(), "独立判断通过后才生成正文");
            assertTrue(fixture.decisions.isEmpty());
            assertEquals(1, fixture.agentRuns);
            var request = fixture.requests.getFirst();
            assertNull(request.executionContext().userId());
            assertEquals("CHAT", request.executionContext().trigger());
            assertTrue(request.history().stream().anyMatch(message -> message.content().contains("周末去爬山吧") && message.content().contains("qq-b")));
            assertEquals(AiChatbotMediaTool.GUEST_TOOLS, request.executionContext().allowedToolNames());
            assertTrue(request.executionContext().allowedToolNames().contains("game_assistant.steam_query"));
            assertTrue(request.executionContext().allowedToolNames().contains("game_assistant.epic_free_games"));
            assertTrue(request.executionContext().allowedToolNames().contains("ai_chatbot.get_life_state"));
            assertFalse(request.executionContext().allowedToolNames().contains("*"));
            assertTrue(request.toolCallingEnabled(), "默认公开检索不依赖旧自主工具开关");
            assertTrue(request.systemPrompt().contains("web.search"));
            assertTrue(request.executionContext().permissions().isEmpty());
            assertTrue(request.executionContext().grantedWriteToolNames().isEmpty());
            assertEquals(1, fixture.sent.size());
            assertFalse(fixture.sent.getFirst().content().content().contains("CQ:at"));
            assertEquals(0, fixture.documents.count("user-memory"));
            assertEquals(0, fixture.documents.count("memory-profile"));
            assertEquals(1L, fixture.documents.findById("reply-state", "connection:group").orElseThrow().get("replies"));
            fixture.conversations.accept(event("2", "qq-a", "我准备好了", false, Map.of())).toCompletableFuture().join();
            assertEquals(1, fixture.requests.size(), "冷却内的普通补充进入上下文，但不再触发接话判断和正文生成");
            assertEquals(1, fixture.assessments.size());
            assertTrue(fixture.documents.findById("group-history", "connection:group").orElseThrow().toString().contains("我准备好了"));
        }
    }
    @Test void publicRetrievalOptOutDoesNotGrantWebOrWikiThroughTheOtherToolSwitch() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL"), "groupToolOpenAccess", false, "randomToolCallingEnabled", true));
            fixture.conversations.accept(event("public-off", "qq-a", "查一下这个话题", false, Map.of())).toCompletableFuture().join();
            var request = fixture.requests.getFirst();
            assertTrue(request.toolCallingEnabled());
            assertEquals(AiChatbotMediaTool.guestTools(false), request.executionContext().allowedToolNames());
            assertFalse(request.executionContext().allowedToolNames().contains("game_assistant.steam_query"));
            assertFalse(request.executionContext().allowedToolNames().contains("game_assistant.epic_free_games"));
            assertFalse(request.executionContext().allowedToolNames().contains("*"));
            assertTrue(request.executionContext().permissions().isEmpty());
        }
    }

    @Test void visitorOptOutAndModelSilenceProduceNoReply() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("allowUnboundReplies", false, "conversation", Map.of("mode", "NATURAL")));
            fixture.conversations.accept(event("1", "qq-a", "如何配置这个插件？", false, Map.of())).toCompletableFuture().join();
            assertTrue(fixture.requests.isEmpty()); assertTrue(fixture.sent.isEmpty());
        }
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL")));
            fixture.answer = "[[no-reply]]";
            fixture.conversations.accept(event("2", "qq-a", "这个插件怎么配置的还没记住", false, Map.of())).toCompletableFuture().join();
            assertEquals(1, fixture.requests.size()); assertTrue(fixture.sent.isEmpty());
            assertFalse(fixture.documents.findById("reply-state", "connection:group").orElse(Map.of()).containsKey("replies"));
        }
    }
    @Test void silentControlsSuppressAllReplyModesForBoundAndGuestUsers() {
        for (String mode : List.of("MENTION", "CHAT", "RANDOM")) {
            for (boolean bound : List.of(false, true)) try (var fixture = new Fixture()) {
                fixture.policy(Map.of("randomProbability", 1d, "conversation", Map.of("mode", "CHAT".equals(mode) ? "NATURAL" : "RANDOM")));
                fixture.stickers.add(new online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotImageDecoder()
                        .decode(ChatbotTestSupport.png(Color.GREEN), "ALL", 1), "开心", "微笑", List.of("开心"), "", "connection", "group", "UPLOAD", true);
                if (bound) fixture.trustedSender.set(new PluginUserProfile(123L, "bound", "群友", null, null, null, "", "ACTIVE"));
                fixture.answer = "```text\n[[NO_REPLY]]\n```";
                fixture.conversations.accept(event("silent", "qq-a", "CHAT".equals(mode) ? "请问如何配置服务器？" : "今天状态不错", "MENTION".equals(mode), Map.of()))
                        .toCompletableFuture().join();
                assertEquals(1, fixture.requests.size());
                assertEquals(mode, fixture.requests.getFirst().executionContext().trigger());
                assertTrue(fixture.sent.isEmpty(), mode + ": no empty message, mention or media may be sent");
                var state = fixture.documents.findById("reply-state", "connection:group").orElse(Map.of());
                assertFalse(state.containsKey("replies"));
                assertTrue(fixture.documents.findAll("activity-event", 1, 100).stream()
                        .noneMatch(row -> List.of("REPLY_COMPLETED", "REPLY_FAILED").contains(row.get("type"))));
                var history = fixture.documents.findById("group-history", "connection:group").orElseThrow();
                assertFalse(history.toString().contains("NO_REPLY"));
                assertEquals(0, fixture.documents.count("user-memory"));
            }
        }
    }
    @Test void anAnswerExplainingNoReplyIsStillDelivered() {
        try (var fixture = new Fixture()) {
            fixture.answer = "[[NO_REPLY]] 是让机器人保持沉默的控制标记。";
            fixture.conversations.accept(event("explain", "qq-a", "这个标记什么意思", true, Map.of())).toCompletableFuture().join();
            assertEquals(1, fixture.sent.size());
            assertTrue(fixture.sent.getFirst().content().content().contains("控制标记"));
        }
    }
    @Test void guestUsersShareSameGroupHistoryAndTransportFailureDoesNotCountAsCompleted() {
        try (var fixture = new Fixture()) {
            fixture.conversations.accept(event("1", "qq-a", "你好", true, Map.of())).toCompletableFuture().join();
            fixture.conversations.accept(event("2", "qq-b", "你好", true, Map.of())).toCompletableFuture().join();
            fixture.conversations.accept(event("3", "qq-a", "再聊聊", true, Map.of())).toCompletableFuture().join();
            assertTrue(fixture.requests.get(1).history().stream().anyMatch(message -> message.content().contains("qq-a")));
            assertTrue(fixture.requests.get(2).history().stream().anyMatch(message -> message.content().contains("qq-b")));
        }
        try (var fixture = new Fixture()) {
            fixture.sendResult = CompletableFuture.failedFuture(new IllegalStateException("platform rejected"));
            assertThrows(java.util.concurrent.CompletionException.class, () -> fixture.conversations.accept(event("4", "qq-a", "你好", true, Map.of())).toCompletableFuture().join());
            assertTrue(fixture.documents.findById("reply-state", "connection:group").isEmpty());
            assertEquals(0, fixture.documents.count("memory-profile"));
        }
    }
    @Test void imageOnlyMessageReachesVisionAndSafeCollectionIsEnabledWithoutReply() {
        Map<String, Object> image = Map.of("segments", List.of(Map.of("type", "image", "data", Map.of("url", "https://cdn.example/image.png"))));
        try (var fixture = new Fixture()) {
            fixture.enableVision();
            fixture.conversations.accept(event("1", "qq-a", "", true, image)).toCompletableFuture().join();
            assertTrue(fixture.requests.getFirst().userPrompt().contains("蓝色笑脸"));
            assertEquals(1, fixture.imageDownloads);
        }
        try (var fixture = new Fixture()) {
            fixture.enableVision();
            fixture.policy(Map.of("media", Map.of("recognizeImages", true, "collectStickers", true, "stickerReplies", true, "imageSearch", false)));
            var event = event("2", "qq-b", "", false, image);
            fixture.conversations.accept(event).toCompletableFuture().join(); fixture.conversations.accept(event).toCompletableFuture().join();
            assertEquals(1, fixture.imageDownloads); assertTrue(fixture.requests.isEmpty());
            var page = fixture.stickers.page("", "", "", 1, 10);
            assertEquals(1, page.total()); assertTrue(page.items().getFirst().enabled());
            assertEquals("LOW", page.items().getFirst().riskLevel());
            assertEquals("group", page.items().getFirst().channelId());
        }
    }
    @Test void randomChatCanSendAStickerWithoutExplicitRequestOrAccessToOtherTools() {
        for (boolean bound : List.of(false, true)) try (var fixture = new Fixture()) {
            fixture.policy(Map.of("randomProbability", 1d, "randomToolCallingEnabled", false, "groupToolOpenAccess", false));
            if (bound) fixture.trustedSender.set(new PluginUserProfile(123L, "bound", "群友", null, null, null, "", "ACTIVE"));
            var image = new online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotImageDecoder()
                    .decode(ChatbotTestSupport.png(Color.GREEN), "ALL", 1);
            var sticker = fixture.stickers.add(image, "庆祝", "开心庆祝", List.of("开心"), "1/1", "connection", "group", "UPLOAD", true);
            fixture.answer = "太好了！\n[[chat-image:sticker:" + sticker.id() + "]]";
            fixture.toolResults = List.of(fixture.media.candidates(new online.yudream.base.plugin.spi.system.ai.PluginAiExecutionContext(
                    bound ? 123L : null, "qq-a", "connection", "group", "random", "RANDOM", "trace", List.of(), List.of()), "开心", false));
            fixture.conversations.accept(event("random", "qq-a", "终于过关啦！", false, Map.of())).toCompletableFuture().join();
            var request = fixture.requests.getFirst();
            assertEquals("RANDOM", request.executionContext().trigger());
            assertTrue(request.toolCallingEnabled());
            assertEquals(List.of(AiChatbotMediaTool.STICKERS), request.executionContext().allowedToolNames());
            assertTrue(request.executionContext().permissions().isEmpty());
            assertTrue(request.systemPrompt().contains("无需用户明确要求"));
            assertEquals(1, fixture.sent.size());
            assertEquals(1, fixture.sent.getFirst().content().attachments().size());
            assertTrue(fixture.sent.getFirst().content().attachments().getFirst().url().startsWith("base64://"));
        }
    }
    @Test void preselectedStickersCanBeChosenInEveryReplyModeWithoutAnotherToolOrAiCall() {
        for (String mode : List.of("MENTION", "CHAT", "RANDOM")) {
            for (boolean bound : List.of(false, true)) try (var fixture = new Fixture()) {
                fixture.policy(Map.of("randomProbability", 1d, "randomToolCallingEnabled", false,
                        "conversation", Map.of("mode", "CHAT".equals(mode) ? "NATURAL" : "RANDOM")));
                if (bound) fixture.trustedSender.set(new PluginUserProfile(123L, "bound", "群友", null, null, null, "", "ACTIVE"));
                var sticker = fixture.stickers.add(new online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotImageDecoder()
                        .decode(ChatbotTestSupport.png(Color.GREEN), "ALL", 1), "庆祝", "开心庆祝", List.of("开心"), "", "connection", "group", "UPLOAD", true);
                fixture.answer = "太好了！\n[[chat-image:sticker:" + sticker.id() + "]]";
                fixture.conversations.accept(event("preselected", "qq-a", "CHAT".equals(mode) ? "开心过关啦，要不要庆祝一下？" : "终于过关啦！", "MENTION".equals(mode), Map.of()))
                        .toCompletableFuture().join();
                assertEquals(1, fixture.requests.size()); assertTrue(fixture.toolResults.isEmpty());
                assertEquals(mode, fixture.requests.getFirst().executionContext().trigger());
                assertTrue(fixture.requests.getFirst().userPrompt().contains("<available-stickers>"));
                assertTrue(fixture.requests.getFirst().userPrompt().contains("sticker:" + sticker.id()));
                assertEquals(1, fixture.sent.getFirst().content().attachments().size());
                assertFalse(fixture.documents.findAll("group-history", 1, 10).toString().contains("available-stickers"));
            }
        }
    }
    @Test void preselectionHonorsOptOutAndSuccessfulSendsRotateWhileFailedSendsDoNot() {
        try (var fixture = new Fixture()) {
            var sticker = fixture.stickers.add(new online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotImageDecoder()
                    .decode(ChatbotTestSupport.png(Color.GREEN), "ALL", 1), "庆祝", "开心庆祝", List.of("开心"), "", "connection", "group", "UPLOAD", true);
            fixture.answer = "太好了！\n[[chat-image:sticker:" + sticker.id() + "]]";
            fixture.sendResult = CompletableFuture.failedFuture(new IllegalStateException("platform rejected"));
            assertThrows(java.util.concurrent.CompletionException.class, () -> fixture.conversations.accept(event("failed-sticker", "qq-a", "开心", true, Map.of())).toCompletableFuture().join());
            assertFalse(fixture.media.prepareReply(event("retry", "qq-a", "开心", true, Map.of()), fixture.policies.get("connection", "group")).results().isEmpty());
            fixture.sendResult = CompletableFuture.completedFuture(new PluginMessageResult(List.of("sent"), false, false));
            fixture.conversations.accept(event("sent-sticker", "qq-a", "开心", true, Map.of())).toCompletableFuture().join();
            assertTrue(fixture.media.prepareReply(event("next", "qq-a", "开心", true, Map.of()), fixture.policies.get("connection", "group")).results().isEmpty());
            fixture.policy(Map.of("media", Map.of("stickerReplies", false)));
            fixture.conversations.accept(event("opt-out", "qq-a", "开心", true, Map.of())).toCompletableFuture().join();
            assertFalse(fixture.requests.getLast().userPrompt().contains("available-stickers"));
            assertTrue(fixture.sent.getLast().content().attachments().isEmpty());
        }
    }
    @Test void contextualTagsUseOnlyRecentChatFromTheSameGroup() {
        try (var fixture = new Fixture()) {
            fixture.enableVision();
            fixture.conversations.accept(event("context", "qq-b", "今晚又要加班到很晚", false, Map.of())).toCompletableFuture().join();
            fixture.documents.save("group-history", "connection:other", Map.of("messages", List.of(Map.of("role", "user", "content", "其他群的秘密"))));
            var images = Map.<String, Object>of("segments", List.of(Map.of("type", "image", "data", Map.of("url", "https://cdn.example/smile.png"))));
            fixture.conversations.accept(event("smile", "qq-a", "笑着活下去", false, images)).toCompletableFuture().join();
            var prompt = fixture.imageRequests.getFirst().userPrompt();
            assertTrue(prompt.contains("今晚又要加班到很晚")); assertTrue(prompt.contains("笑着活下去"));
            assertFalse(prompt.contains("其他群的秘密"));
            assertEquals(1, fixture.stickers.page("", "", "enabled", 1, 10).total());
        }
    }
    @Test void capturesTrustedIdentityOnEventThreadBeforeScheduling() {
        try (var fixture = new Fixture()) {
            var sender = new PluginUserProfile(9007199254740993L, "bound", "群友", null, null, null, "", "ACTIVE");
            fixture.trustedSender.set(sender);
            try {
                fixture.conversations.accept(event("identity", "official-openid", "你好", true, Map.of()))
                        .toCompletableFuture().join();
            } finally { fixture.trustedSender.remove(); }
            assertEquals(sender.id(), fixture.requests.getFirst().executionContext().userId());
            assertEquals(1, fixture.agentRuns);
        }
    }
    @Test void sandboxStartsAiOnCallbackThreadAndDoesNotWriteProductionState() {
        try (var fixture = new Fixture()) {
            Thread callbackThread = Thread.currentThread();
            fixture.onAiRequest = request -> assertSame(callbackThread, Thread.currentThread());
            var event = new PluginEvent("sandbox-event", "message_receive", "milky", "guest", "group", "你好", null, null,
                    Map.of("mentions", List.of("bot"), "sandboxSessionId", "s1", "sandboxPolicyConnectionId", "connection"),
                    "message_receive", Map.of(), "devtools-sandbox:s1", "bot", "sandbox-event");
            var completion = fixture.conversations.accept(event);
            assertEquals(1, fixture.requests.size(), "host must observe the AI task before the event callback returns");
            completion.toCompletableFuture().join();
            assertEquals(0, fixture.documents.count("message-log"));
            assertEquals(0, fixture.documents.count("reply-state"));
            assertEquals(0, fixture.documents.count("group-history"));
        }
    }
    @Test void groupKnowledgeObservesUntriggeredGuestsAndIsRecalledBeforeTheirReply() {
        try (var fixture = new Fixture(); var web = new online.yudream.plugin.aichatbot.infrastructure.knowledge.AiChatbotKnowledgeWebClient()) {
            var knowledge = new AiChatbotKnowledgeService(fixture.documents);
            try (var automation = new AiChatbotKnowledgeAutomation(fixture.documents, knowledge, fixture.policies, ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> { throw new AssertionError("不应调用 AI"); }), web)) {
                fixture.conversations.configureKnowledge(knowledge, automation);
                fixture.conversations.accept(event("memory-1", "unbound", "土豆是我们游戏服的别称", false, Map.of())).toCompletableFuture().join();
                assertTrue(fixture.requests.isEmpty()); assertEquals(1, automation.status("connection", "group").pending());
                knowledge.save(new online.yudream.plugin.aichatbot.application.dto.AiChatbotKnowledge.Save("", "connection", "group", "游戏服", "THING", List.of("土豆"), "别称", "土豆指本群游戏服务器", "", "本群", "ACTIVE", true, 0), "admin");
                fixture.conversations.accept(event("memory-2", "unbound", "土豆是什么", true, Map.of())).toCompletableFuture().join();
                assertTrue(fixture.requests.getFirst().userPrompt().contains("土豆指本群游戏服务器"));
                assertTrue(fixture.requests.getFirst().executionContext().allowedToolNames().contains("ai_chatbot.search_knowledge"));
                var sandbox = new PluginEvent("sandbox-memory", "message_receive", "milky", "guest", "group", "土豆是什么", null, null,
                        Map.of("mentions", List.of("bot"), "sandboxSessionId", "memory-sandbox", "sandboxPolicyConnectionId", "connection"),
                        "message_receive", Map.of(), "devtools-sandbox:memory-sandbox", "bot", "sandbox-memory");
                fixture.conversations.accept(sandbox).toCompletableFuture().join();
                assertEquals(2, automation.status("connection", "group").pending(), "沙箱不得写入群记忆缓冲");
            }
        }
    }

    @Test void legacyQuestionSettingCannotStartAContextFreeQuestionAnswerBranch() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("questionReply", Map.of("enabled", true, "probability", 1, "cooldownSeconds", 1)));
            fixture.conversations.accept(event("old-question", "qq", "请问怎么安装？", false, Map.of())).toCompletableFuture().join();
            assertTrue(fixture.requests.isEmpty()); assertTrue(fixture.decisions.isEmpty());
            assertTrue(fixture.documents.findById("group-history", "connection:group").orElseThrow().toString().contains("请问怎么安装"));
        }
    }
    @Test void boundMentionKeepsTheWholeGroupContextAndDoesNotReadAnotherGroup() {
        try (var fixture = new Fixture()) {
            fixture.conversations.accept(event("before", "qq-b", "我计划周末去爬山", false, Map.of())).toCompletableFuture().join();
            fixture.documents.save("group-history", "connection:other", Map.of("messages", List.of(Map.of("role", "user", "content", "别的群的秘密"))));
            fixture.documents.save("user-memory", "connection:group:123", Map.of("messages", List.of(Map.of("role", "user", "content", "旧版个人缓存不能覆盖公共话题"))));
            fixture.trustedSender.set(new PluginUserProfile(123L, "bound", "甲", null, null, null, "", "ACTIVE"));
            fixture.conversations.accept(event("mention", "qq-a", "你觉得他的计划怎么样", true, Map.of())).toCompletableFuture().join();
            var request = fixture.requests.getFirst();
            assertTrue(request.history().stream().anyMatch(message -> message.content().contains("计划周末去爬山")));
            assertFalse(request.history().toString().contains("别的群的秘密"));
            assertFalse(request.history().toString().contains("旧版个人缓存"));
            assertEquals(123L, request.executionContext().userId());
        }
    }
    @Test void mergesSeveralMembersIntoOneTurnAndOnlyMentionsOnceAcrossSeveralReplies() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "mergeWindowMillis", 100, "replyIntervalMillis", 0)));
            fixture.answer = "{\"messages\":[\"那就周六早上八点半在地铁站北口集合，迟到的人要请大家喝奶茶，顺便把登山杖也带上。\",\"记得带伞，山里下午大概率有雨，别像上次一样淋成落汤鸡。\"]}";
            var first = fixture.conversations.accept(event("a", "qq-a", "周末去爬山", true, Map.of()));
            var second = fixture.conversations.accept(event("b", "qq-b", "我也要去", false, Map.of()));
            CompletableFuture.allOf(first.toCompletableFuture(), second.toCompletableFuture()).get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, fixture.requests.size());
            assertTrue(fixture.requests.getFirst().userPrompt().contains("周末去爬山"));
            assertTrue(fixture.requests.getFirst().userPrompt().contains("我也要去"));
            assertEquals(2, fixture.sent.size());
            assertTrue(fixture.sent.getFirst().content().content().startsWith("[CQ:at,qq=qq-a]"));
            assertEquals("记得带伞，山里下午大概率有雨，别像上次一样淋成落汤鸡。", fixture.sent.get(1).content().content());
            assertEquals(2L, fixture.documents.findById("reply-state", "connection:group").orElseThrow().get("replies"));
        }
    }
    @Test void sameTopicFollowUpCanKeepARelevantDraftAfterInitialAssessment() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "decisionIntervalSeconds", 1)));
            var answer = new CompletableFuture<PluginAiChatResponse>(); fixture.pendingAnswer = answer;
            var first = fixture.conversations.accept(event("old", "qq-a", "周末去爬山", false, Map.of()));
            await(() -> fixture.requests.size() == 1);
            assertTrue(fixture.decisions.isEmpty());
            var next = fixture.conversations.accept(event("new", "qq-b", "好啊我也去", false, Map.of()));
            await(() -> fixture.documents.findById("group-history", "connection:group").orElseThrow().toString().contains("我也去"));
            fixture.pendingAnswer = null; fixture.answer = "[[NO_REPLY]]";
            answer.complete(new PluginAiChatResponse("{\"messages\":[\"那我也来凑个热闹\"]}", List.of()));
            CompletableFuture.allOf(first.toCompletableFuture(), next.toCompletableFuture()).get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, fixture.sent.size());
            assertEquals(1, fixture.decisions.size());
            assertTrue(fixture.decisions.getFirst().state().toString().contains("好啊我也去"));
            assertTrue(fixture.sent.getFirst().content().content().contains("凑个热闹"));
        }
    }
    @Test void newerMessagesArrivingDuringDraftReviewAreReviewedWithoutLosingAnApprovedDraft() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "decisionIntervalSeconds", 1)));
            var answer = new CompletableFuture<PluginAiChatResponse>(); fixture.pendingAnswer = answer;
            var first = fixture.conversations.accept(event("first", "qq-a", "周末去爬山", false, Map.of()));
            await(() -> fixture.requests.size() == 1);
            var second = fixture.conversations.accept(event("second", "qq-b", "好啊一起", false, Map.of()));
            await(() -> fixture.documents.findById("group-history", "connection:group").orElseThrow().toString().contains("好啊一起"));
            var review = new CompletableFuture<PluginAiDecisionResponse>(); fixture.pendingDecision = review;
            fixture.pendingAnswer = null; fixture.answer = "[[NO_REPLY]]";
            answer.complete(new PluginAiChatResponse("那我也来凑个热闹", List.of()));
            await(() -> fixture.decisions.size() == 1);
            var third = fixture.conversations.accept(event("third", "qq-c", "我们上午出发吧", false, Map.of()));
            await(() -> fixture.documents.findById("group-history", "connection:group").orElseThrow().toString().contains("上午出发"));
            fixture.pendingDecision = null;
            review.complete(freshResponse(true));
            CompletableFuture.allOf(first.toCompletableFuture(), second.toCompletableFuture(), third.toCompletableFuture()).get(4, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, fixture.sent.size());
            assertEquals(2, fixture.decisions.size());
            assertTrue(fixture.decisions.getLast().state().toString().contains("上午出发"));
        }
    }

    @Test void punctuationDuringGenerationDoesNotDiscardTheDraftOrCallTheJudgeAgain() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "decisionIntervalSeconds", 1)));
            var answer = new CompletableFuture<PluginAiChatResponse>(); fixture.pendingAnswer = answer;
            var first = fixture.conversations.accept(event("first", "qq-a", "聊聊周末计划", false, Map.of()));
            await(() -> fixture.requests.size() == 1);
            var punctuation = fixture.conversations.accept(event("dash", "qq-b", "-", false, Map.of()));
            fixture.pendingAnswer = null; fixture.answer = "[[NO_REPLY]]";
            answer.complete(new PluginAiChatResponse("打算出去走走", List.of()));
            CompletableFuture.allOf(first.toCompletableFuture(), punctuation.toCompletableFuture()).get(4, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, fixture.sent.size());
            assertTrue(fixture.decisions.isEmpty());
        }
    }

    @Test void newTopicArrivesWhileModelIsRunningAndCanVetoAnOutdatedDraft() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "decisionIntervalSeconds", 1)));
            var gate = new CompletableFuture<PluginAiChatResponse>(); fixture.pendingAnswer = gate;
            var first = fixture.conversations.accept(event("old", "qq-a", "周末去爬山", false, Map.of()));
            await(() -> fixture.requests.size() == 1);
            fixture.freshDraft = false;
            var next = fixture.conversations.accept(event("new", "qq-b", "不聊爬山了，今晚这部电影怎么样", false, Map.of()));
            await(() -> fixture.documents.findById("group-history", "connection:group").orElseThrow().toString().contains("这部电影"));
            fixture.pendingAnswer = null; fixture.answer = "[[NO_REPLY]]";
            gate.complete(new PluginAiChatResponse("{\"messages\":[\"周末我也去爬山\"]}", List.of()));
            CompletableFuture.allOf(first.toCompletableFuture(), next.toCompletableFuture()).get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(fixture.sent.isEmpty());
            assertEquals(1, fixture.decisions.size());
            assertTrue(fixture.decisions.getLast().state().toString().contains("这部电影"));
            assertTrue(fixture.decisions.getLast().state().toString().contains("draft"));
        }
    }
    @Test void multiMessageReplyCountsActualSendsAndStopsAtHourlyLimit() {
        try (var fixture = new Fixture()) {
            fixture.policy(Map.of("hourlyReplyLimit", 2));
            fixture.answer = "{\"messages\":[\"这周的开荒安排先定在周六晚上八点钟，集合地点还是上次那个地铁站的老地方，大家记得提前十分钟上线集合。\",\"这次要记得准备好防具和武器。\",\"第三条消息不能发出去。\"]}";
            fixture.conversations.accept(event("multi", "qq", "聊两句", true, Map.of())).toCompletableFuture().join();
            assertEquals(2, fixture.sent.size());
            assertEquals("这次要记得准备好防具和武器。第三条消息不能发出去。", fixture.sent.getLast().content().content());
            assertEquals(2L, fixture.documents.findById("reply-state", "connection:group").orElseThrow().get("replies"));
            String history = fixture.documents.findById("group-history", "connection:group").orElseThrow().toString();
            assertTrue(history.contains("这周的开荒安排")); assertTrue(history.contains("准备好防具和武器"));
        }
    }
    @Test void pluginDisablePreventsLateModelOutput() throws Exception {
        try (var fixture = new Fixture()) {
            var gate = new CompletableFuture<PluginAiChatResponse>(); fixture.pendingAnswer = gate;
            var running = fixture.conversations.accept(event("late", "qq", "聊一下", true, Map.of()));
            await(() -> fixture.requests.size() == 1);
            fixture.conversations.close();
            gate.complete(new PluginAiChatResponse("{\"messages\":[\"不能迟到发出\"]}", List.of()));
            assertTrue(running.toCompletableFuture().isDone()); assertTrue(fixture.sent.isEmpty());
        }
    }
    @Test void pluginDisableCancelsMentionWithoutFailureLogOrLateOutput() throws Exception {
        for (boolean failure : List.of(false, true)) try (var fixture = new Fixture(); var logs = new ConversationLogs()) {
            var answer = new CompletableFuture<PluginAiChatResponse>(); fixture.pendingAnswer = answer;
            fixture.conversations.onMessage(event("updating-mention", "qq", "测试回复", true, Map.of()));
            await(() -> fixture.requests.size() == 1);
            assertTrue(fixture.assessments.isEmpty(), "明确 @ 不经过自然接话概率判断");
            fixture.conversations.close();
            fixture.conversations.close();
            var cancelled = fixture.traces.page("", "", "MENTION", "SKIPPED", "", null, null, 1, 10);
            assertEquals(1, cancelled.total());
            assertEquals("PLUGIN_DISABLED", cancelled.items().getFirst().reason());
            if (failure) answer.completeExceptionally(new java.util.concurrent.CancellationException());
            else answer.complete(new PluginAiChatResponse("不能迟到发出", List.of()));
            assertTrue(fixture.sent.isEmpty());
            assertTrue(fixture.traces.page("", "", "", "FAILED", "", null, null, 1, 10).items().isEmpty());
            assertTrue(logs.warnings().isEmpty(), () -> "停用取消不应报错：" + logs.warnings());
        }
    }
    @Test void pluginDisableCancelsMergedMessagesWithoutFailureLog() throws Exception {
        try (var fixture = new Fixture(); var logs = new ConversationLogs()) {
            fixture.policy(Map.of("conversation", Map.of("mode", "NATURAL", "mergeWindowMillis", 5000, "maxWaitMillis", 10000)));
            fixture.conversations.onMessage(event("updating-queued", "qq", "测试回复", true, Map.of()));
            await(() -> fixture.documents.findById("group-history", "connection:group").isPresent());
            fixture.conversations.close();
            assertTrue(fixture.requests.isEmpty()); assertTrue(fixture.sent.isEmpty());
            assertTrue(logs.warnings().isEmpty(), () -> "排队消息停用取消不应报错：" + logs.warnings());
        }
    }
    @Test void modelCancellationWhileEnabledStillRecordsARealFailure() throws Exception {
        try (var fixture = new Fixture(); var logs = new ConversationLogs()) {
            var answer = new CompletableFuture<PluginAiChatResponse>(); fixture.pendingAnswer = answer;
            fixture.conversations.onMessage(event("unexpected-cancel", "qq", "测试回复", true, Map.of()));
            await(() -> fixture.requests.size() == 1);
            answer.completeExceptionally(new java.util.concurrent.CompletionException(new java.util.concurrent.CancellationException()));
            await(() -> !logs.warnings().isEmpty());
            var failed = fixture.traces.page("", "", "MENTION", "FAILED", "", null, null, 1, 10).items().getFirst();
            assertEquals("AGENT_ERROR", failed.reason());
            assertTrue(fixture.traces.detail(failed.id()).stages().stream()
                    .anyMatch(stage -> "error".equals(stage.code()) && "CancellationException".equals(stage.data().get("type"))));
        }
    }

    private static final class ConversationLogs implements AutoCloseable {
        private final java.util.logging.Logger logger = java.util.logging.Logger.getLogger(AiChatbotConversationService.class.getName());
        private final List<java.util.logging.LogRecord> records = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord record) { records.add(record); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        ConversationLogs() { logger.addHandler(handler); }
        List<String> warnings() { return records.stream().filter(record -> record.getLevel().intValue() >= java.util.logging.Level.WARNING.intValue())
                .map(java.util.logging.LogRecord::getMessage).toList(); }
        @Override public void close() { logger.removeHandler(handler); }
    }
    private static PluginAiDecisionResponse freshResponse(boolean fresh) {
        return new PluginAiDecisionResponse(Map.of("fresh", AiChatbotParticipationServiceTest.noul(fresh ? 1 : 0)), "judge", "cheap", 10L, 2L, "run");
    }
    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue(condition.getAsBoolean(), "等待异步链路达到指定状态超时");
    }

    @Test void lifeStateGeneratesInBackgroundAndOnlyInjectsTheCurrentSlotWithoutPersistingThePrompt() throws Exception {
        try (var fixture = new Fixture(); var models = new AiChatbotModelFallback()) {
            var pending = new CompletableFuture<PluginAiChatResponse>();
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            PluginAiService stateAi = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> { calls.incrementAndGet(); return pending; });
            var clock = java.time.Clock.fixed(java.time.Instant.parse("2026-11-02T00:30:00Z"), java.time.ZoneOffset.UTC);
            try (var life = new AiChatbotLifeStateService(fixture.documents, fixture.policies, stateAi, models, clock)) {
                life.saveSettings(new online.yudream.plugin.aichatbot.application.dto.AiChatbotLifeState.Settings("connection", "group", true, "Asia/Shanghai", 3, "", null));
                fixture.conversations.configureLifeState(life);
                fixture.conversations.accept(event("life-first", "qq-a", "你好", true, Map.of())).toCompletableFuture().get(1, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals(1, fixture.sent.size(), "生成尚未返回时，正常聊天仍应完成");
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
                while (calls.get() == 0 && System.nanoTime() < deadline) Thread.sleep(5);
                assertEquals(1, calls.get());
                pending.complete(new PluginAiChatResponse(AiChatbotLifeStateServiceTest.answer("2026-11-02"), List.of()));
                while (life.status("connection", "group").running() && System.nanoTime() < deadline) Thread.sleep(5);
                assertNotNull(life.status("connection", "group").state());
                fixture.conversations.accept(event("life-second", "qq-a", "你在做什么", true, Map.of())).toCompletableFuture().join();
                var request = fixture.requests.getLast();
                assertTrue(request.userPrompt().contains("图书馆读书"));
                assertFalse(request.systemPrompt().contains("图书馆读书"));
                assertFalse(request.systemPrompt().contains("深夜阅读"));
                assertTrue(request.history().stream().noneMatch(message -> message.content().contains("图书馆读书")));
                assertFalse(ChatbotTestSupport.JSON.writeValueAsString(fixture.documents.findById("group-history", "connection:group").orElseThrow()).contains("图书馆读书"));
                assertEquals(1, calls.get());
            }
        }
    }

    @Test void sandboxChatNeverGeneratesOrWritesProductionLifeState() {
        try (var fixture = new Fixture(); var models = new AiChatbotModelFallback()) {
            PluginAiService stateAi = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> { throw new AssertionError("沙盒不能生成生产生活状态"); });
            try (var life = new AiChatbotLifeStateService(fixture.documents, fixture.policies, stateAi, models)) {
                life.saveSettings(new online.yudream.plugin.aichatbot.application.dto.AiChatbotLifeState.Settings("connection", "group", true, "Asia/Shanghai", 3, "", null));
                fixture.conversations.configureLifeState(life);
                var sandbox = new PluginEvent("sandbox-life", "message_receive", "milky", "guest", "group", "你好", null, null,
                        Map.of("mentions", List.of("bot"), "sandboxSessionId", "life-sandbox", "sandboxPolicyConnectionId", "connection"),
                        "message_receive", Map.of(), "devtools-sandbox:life-sandbox", "bot", "sandbox-life");
                fixture.conversations.accept(sandbox).toCompletableFuture().join();
                assertEquals(1, fixture.requests.size());
                assertEquals(0, fixture.documents.count(AiChatbotLifeStateService.JOBS));
                assertEquals(0, fixture.documents.count(AiChatbotLifeStateService.DAYS));
                assertFalse(life.status("connection", "group").running());
            }
        }
    }

    private static PluginEvent event(String id, String qq, String content, boolean mention, Map<String, Object> nativeData) {
        return new PluginEvent(id, "message_receive", "milky", qq, "group", content, null, null,
                Map.of("mentions", mention ? List.of("bot") : List.of()), "message_receive", nativeData, "connection", "bot", id);
    }
    private static final class Fixture implements AutoCloseable {
        final ChatbotTestSupport.Documents documents = new ChatbotTestSupport.Documents();
        final ChatbotTestSupport.Secrets secrets = new ChatbotTestSupport.Secrets();
        final AiChatbotPolicyService policies = new AiChatbotPolicyService(documents);
        final AiChatbotTriggerTraceService traces = new AiChatbotTriggerTraceService(documents);
        final AiChatbotMediaSettingsService settings;
        final AiChatbotStickerService stickers = new AiChatbotStickerService(documents, new ChatbotTestSupport.Files());
        final List<PluginAiChatRequest> requests = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<PluginAiDecisionRequest> decisions = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<PluginAiDecisionRequest> assessments = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<PluginAiDecisionRequest> fallbacks = new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile boolean freshDraft = true;
        volatile CompletionStage<PluginAiChatResponse> pendingAnswer;
        volatile CompletionStage<PluginAiDecisionResponse> pendingDecision;
        volatile CompletionStage<PluginAiDecisionResponse> pendingAssessment;
        volatile CompletionStage<PluginAiDecisionResponse> pendingFallback;
        final List<PluginAiChatRequest> imageRequests = new ArrayList<>();
        List<online.yudream.base.plugin.spi.system.ai.PluginAiToolResult> toolResults = List.of();
        final List<PluginMessageRequest> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        CompletionStage<PluginMessageResult> sendResult = CompletableFuture.completedFuture(new PluginMessageResult(List.of("sent"), false, false));
        String answer = "可以先查看配置说明。";
        int agentRuns;
        boolean persistentImages;
        final AiChatbotModelFallback models = new AiChatbotModelFallback();
        final AiChatbotImageCompletion imageCompletion;
        final ThreadLocal<PluginUserProfile> trustedSender = new ThreadLocal<>();
        java.util.function.Consumer<PluginAiChatRequest> onAiRequest = request -> { };
        int imageDownloads;
        int logDownloads;
        String logText = "[main/INFO]: Loading Minecraft 1.21.1 with Fabric Loader 0.16.10\n[main/ERROR]: Mod loading failed\nCaused by: java.lang.NoClassDefFoundError: example/Dependency\n";
        final AiChatbotRemoteClient remote = new AiChatbotRemoteClient() {
            @Override public byte[] logFile(String url) { logDownloads++; return logText.getBytes(java.nio.charset.StandardCharsets.UTF_8); }
            @Override public byte[] image(String url) { imageDownloads++; return ChatbotTestSupport.png(Color.BLUE); }
            @Override public com.fasterxml.jackson.databind.JsonNode postJson(String endpoint, String key, Map<String, Object> body) {
                return ChatbotTestSupport.JSON.valueToTree(Map.of("choices", List.of(Map.of("message", Map.of("content", "{\"description\":\"蓝色笑脸\",\"tags\":[\"开心\"],\"sticker\":true,\"confidence\":0.95}")))));
            }
        };
        final AiChatbotConversationService conversations;
        final AiChatbotMediaService media;
        Fixture() { this(120_000); }
        Fixture(long timeoutMillis) {
            policy(Map.of());
            PluginAiService ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> switch (method) {
                case "startChat", "startAgent" -> {
                    if (!persistentImages) throw new UnsupportedOperationException();
                    requests.add((PluginAiChatRequest) args[args.length - 1]);
                    yield new online.yudream.base.plugin.spi.system.ai.PluginAiRunHandle("saved-image-run", pendingAnswer);
                }
                case "getRun" -> new online.yudream.base.plugin.spi.system.ai.PluginAiRunSnapshot("saved-image-run", "session",
                        "RUNNING", "1", "", "", toolResults, "", false, null);
                case "decide" -> {
                    var request = (PluginAiDecisionRequest) args[0];
                    if (request.executionContext().trigger().endsWith("_FALLBACK")) {
                        fallbacks.add(request);
                        yield pendingFallback == null ? CompletableFuture.completedFuture(
                                request.executionContext().trigger().startsWith("CHAT_DECISION") ? freshResponse(freshDraft)
                                        : AiChatbotParticipationServiceTest.response("JOIN", true, false, "NEUTRAL", "none")) : pendingFallback;
                    }
                    if ("CHAT_DECISION".equals(request.executionContext().trigger())) {
                        decisions.add(request);
                        yield pendingDecision == null ? CompletableFuture.completedFuture(freshResponse(freshDraft)) : pendingDecision;
                    }
                    assessments.add(request);
                    yield pendingAssessment == null ? CompletableFuture.completedFuture(AiChatbotParticipationServiceTest.response("JOIN", true, false, "NEUTRAL", "none")) : pendingAssessment;
                }
                case "chat", "runAgent" -> {
                    var request = (PluginAiChatRequest) args[args.length - 1];
                    if ("runAgent".equals(method)) agentRuns++;
                    if (!request.imageDataUrls().isEmpty() && "IMAGE_RECOGNITION".equals(request.executionContext().trigger())) {
                        imageRequests.add(request);
                        yield CompletableFuture.completedFuture(new PluginAiChatResponse(
                            "{\"description\":\"蓝色笑脸\",\"tags\":[\"开心\"],\"sticker\":true,\"confidence\":0.95,\"riskLevel\":\"LOW\",\"riskReason\":\"普通卡通表情\"}", List.of()));
                    }
                    onAiRequest.accept(request); requests.add(request);
                    yield pendingAnswer == null ? CompletableFuture.completedFuture(new PluginAiChatResponse(answer, toolResults)) : pendingAnswer;
                }
                case "providers" -> ChatbotTestSupport.ai().providers();
                case "tools", "agents" -> List.of();
                default -> throw new AssertionError(method);
            });
            settings = new AiChatbotMediaSettingsService(documents, secrets, ai);
            var users = ChatbotTestSupport.proxy(PluginUserService.class, (method, args) -> Optional.ofNullable(trustedSender.get()));
            var messaging = ChatbotTestSupport.proxy(PluginMessagingService.class, (method, args) -> {
                if ("send".equals(method)) { sent.add((PluginMessageRequest) args[0]); return sendResult; } return List.of();
            });
            FrameworkServices framework = ChatbotTestSupport.proxy(FrameworkServices.class, (method, args) -> switch (method) {
                case "users" -> users; case "ai" -> ai; case "messaging" -> messaging;
                case "platformFile" -> {
                    byte[] bytes = ChatbotTestSupport.png(Color.BLUE);
                    yield Optional.of(new online.yudream.base.plugin.spi.system.storage.PluginStoredFile("123", "image/png",
                            (long) bytes.length, new java.io.ByteArrayInputStream(bytes)));
                }
                case "messagingRaw" -> ChatbotTestSupport.proxy(PluginMessagingRawService.class,
                        (name, arguments) -> CompletableFuture.completedFuture(Map.of()));
                default -> throw new AssertionError(method);
            });
            PluginContext context = ChatbotTestSupport.proxy(PluginContext.class, (method, args) -> switch (method) {
                case "documents" -> documents; case "framework" -> framework;
                default -> throw new AssertionError(method);
            });
            media = new AiChatbotMediaService(settings, policies, stickers, remote, null, ai);
            imageCompletion = new AiChatbotImageCompletion(ai);
            conversations = new AiChatbotConversationService(context, policies, new AiChatbotMemoryProfileService(documents),
                    new AiChatbotMessageLogService(documents), new AiChatbotActivityService(documents), new AiChatbotAgentService(ai, models, imageCompletion),
                    new AiChatbotWikiService(framework), null, media, timeoutMillis);
            conversations.configureTriggerTraces(traces);
            conversations.configureMinecraftLogs(new AiChatbotMinecraftLogs(remote));
        }
        void policy(Map<String, Object> changes) { policies.save(ChatbotTestSupport.policy(changes)); }
        void enableVision() {
            var values = ChatbotTestSupport.JSON.convertValue(settings.get(), Map.class);
            values.put("visionEnabled", true); values.put("visionProviderCode", "system-vision"); values.put("visionModelCode", "vision");
            settings.save(ChatbotTestSupport.JSON.convertValue(values, online.yudream.plugin.aichatbot.application.dto.AiChatbotMediaSettings.class));
        }
        @Override public void close() { conversations.close(); imageCompletion.close(); models.close(); remote.close(); }
    }
}
