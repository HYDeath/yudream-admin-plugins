package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotGroupPolicy;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AiChatbotPolicyServiceTest {
    @Test void defaultsToMentionOnlyWithoutOverwritingExplicitParticipationModes() {
        var documents = new ChatbotTestSupport.Documents();
        var service = new AiChatbotPolicyService(documents);
        assertEquals("MENTION", service.get("connection", "new").conversation().mode());
        for (var conversation : List.of(Map.of(), Map.of("mode", ""))) {
            documents.save("group-policy", "connection:legacy", Map.of("connectionId", "connection", "channelId", "legacy", "conversation", conversation));
            assertEquals("MENTION", service.get("connection", "legacy").conversation().mode());
        }
        documents.save("group-policy", "connection:legacy", Map.of("connectionId", "connection", "channelId", "legacy"));
        assertEquals("MENTION", service.get("connection", "legacy").conversation().mode());
        for (String mode : List.of("MENTION", "NATURAL", "RANDOM")) {
            service.save(ChatbotTestSupport.policy(Map.of("conversation", Map.of("mode", mode))));
            assertEquals(mode, service.get("connection", "group").conversation().mode());
        }
    }


    @Test void chatSwitchDefaultsOnForNewAndLegacyPoliciesAndIsIsolatedByConnectionAndGroup() {
        var documents = new ChatbotTestSupport.Documents();
        var service = new AiChatbotPolicyService(documents);
        assertTrue(service.get("connection", "new").chatEnabled());
        documents.save("group-policy", "connection:group", Map.of("connectionId", "connection", "channelId", "group"));
        assertTrue(service.get("connection", "group").chatEnabled());
        service.save(ChatbotTestSupport.policy(Map.of("chatEnabled", false)));
        var disabled = service.get("connection", "group");
        assertTrue(disabled.enabled()); assertFalse(disabled.chatEnabled());
        assertFalse(service.allowConversation(disabled, System.currentTimeMillis(), false));
        assertFalse(service.allowConversation(disabled, System.currentTimeMillis(), true));
        assertFalse(service.allowReply(disabled, System.currentTimeMillis(), true));
        assertTrue(service.get("connection", "other").chatEnabled());
        assertTrue(service.get("other", "group").chatEnabled());
        service.save(ChatbotTestSupport.policy(Map.of("chatEnabled", true)));
        assertTrue(service.get("connection", "group").chatEnabled());
    }

    @Test
    void migratesLegacyModelPolicyToBuiltinAgentAndKeepsEmbeddingConfiguration() {
        InMemoryDocuments documents = new InMemoryDocuments();
        documents.save("group-policy", "milky:10001", Map.of(
                "connectionId", "milky",
                "channelId", "10001",
                "providerCode", "embedding-provider",
                "modelCode", "text-embedding-3-small"
        ));

        AiChatbotPolicyService service = new AiChatbotPolicyService(documents);
        AiChatbotGroupPolicy policy = service.get("milky", "10001");

        assertEquals(AiChatbotGroupPolicy.BUILTIN_AGENT_CODE, policy.agentCode());
        assertEquals("embedding-provider", policy.providerCode());
        assertEquals("text-embedding-3-small", policy.modelCode());
        assertEquals("", policy.effectiveProfileProviderCode());
        assertEquals("", policy.effectiveProfileModelCode());
        service.save(policy);
        assertEquals(AiChatbotGroupPolicy.BUILTIN_AGENT_CODE,
                documents.findById("group-policy", "milky:10001").orElseThrow().get("agentCode"));
    }

    @Test
    void newDefaultPolicyPersistsOnlyAgentSelectionForChatRuntime() {
        InMemoryDocuments documents = new InMemoryDocuments();
        AiChatbotPolicyService service = new AiChatbotPolicyService(documents);

        service.save(AiChatbotGroupPolicy.defaults("milky", "10002"));

        Map<String, Object> saved = documents.findById("group-policy", "milky:10002").orElseThrow();
        assertEquals(AiChatbotGroupPolicy.BUILTIN_AGENT_CODE, saved.get("agentCode"));
        assertFalse(saved.containsKey("providerCode"));
        assertFalse(saved.containsKey("modelCode"));
    }

    @Test void oldPoliciesDefaultToMentionOnlyWithoutLosingMediaOrContextConfiguration() {
        var documents = new ChatbotTestSupport.Documents();
        documents.save("group-policy", "connection:group", Map.of("connectionId", "connection", "channelId", "group",
                "randomProbability", 0d, "questionReply", Map.of("enabled", true, "probability", 1d, "cooldownSeconds", 90),
                "groupContextLimit", 24, "media", Map.of("stickerReplies", false)));
        var service = new AiChatbotPolicyService(documents);
        var policy = service.get("connection", "group");
        assertEquals("MENTION", policy.conversation().mode()); assertEquals(24, policy.groupContextLimit());
        assertFalse(policy.media().stickerReplies());
        service.save(policy);
        assertEquals(policy.conversation(), service.get("connection", "group").conversation());
    }
    @Test void profileAnalysisFollowsTheChatModelWithoutUsingEmbeddingConfiguration() {
        var policy = ChatbotTestSupport.policy(Map.of("conversation", Map.of("providerCode", "chat", "modelCode", "chat-model"),
                "providerCode", "embedding", "modelCode", "embedding-model"));
        assertEquals("chat", policy.effectiveProfileProviderCode());
        assertEquals("chat-model", policy.effectiveProfileModelCode());
    }

    @Test void independentMemoryAndChatFallbacksRoundTripWithoutLosingConversationOrChatSwitch() {
        var documents = new ChatbotTestSupport.Documents();
        var service = new AiChatbotPolicyService(documents);
        var policy = ChatbotTestSupport.policy(Map.of("chatEnabled", false,
                "conversation", Map.of("contextCharBudget", 16000, "providerCode", "old-chat", "modelCode", "old-body"),
                "chatModels", Map.of("providerCode", "chat", "modelCode", "body"),
                "memoryModels", Map.of("providerCode", "cheap", "modelCode", "small", "fallbackModels",
                        List.of(Map.of("providerCode", "backup", "modelCode", "small-backup")))));
        service.save(policy);
        var saved = service.get("connection", "group");
        assertFalse(saved.chatEnabled());
        assertEquals(16000, saved.conversation().contextCharBudget());
        assertEquals(policy.chatModels(), saved.chatModels());
        assertEquals(policy.memoryModels(), saved.memoryModels());
        assertEquals("cheap", saved.effectiveProfileProviderCode());
    }

    @Test void legacyConversationGetsParticipationDefaultsAndIndependentJevSelectionRoundTrips() {
        var documents = new ChatbotTestSupport.Documents();
        documents.save("group-policy", "connection:group", Map.of("connectionId", "connection", "channelId", "group",
                "conversation", Map.of("mode", "NATURAL", "providerCode", "chat", "modelCode", "body-model",
                        "mergeWindowMillis", 1500, "maxWaitMillis", 6000, "decisionIntervalSeconds", 12,
                        "followUpSeconds", 90, "maxReplyMessages", 3, "replyIntervalMillis", 900, "contextCharBudget", 24000)));
        var service = new AiChatbotPolicyService(documents);
        var legacy = service.get("connection", "group").conversation();
        assertEquals("chat", legacy.decisionProviderUsage());
        assertEquals("chat", legacy.decisionProviderCode());
        assertEquals("body-model", legacy.decisionModelCode());
        assertEquals(0.15, legacy.participation().probabilityMin());
        assertEquals(0.45, legacy.participation().probabilityMax());
        assertTrue(legacy.participation().fallbackToChatOnFailure());
        service.save(ChatbotTestSupport.policy(Map.of("conversation", Map.of(
                "providerCode", "chat", "modelCode", "body-model", "participation", Map.of(
                        "providerUsage", "decision", "providerCode", "judge", "modelCode", "jev-latest",
                        "interests", "Minecraft 建筑", "probabilityMin", 0.1, "probabilityMax", 0.4, "fallbackToChatOnFailure", false)))));
        var saved = service.get("connection", "group").conversation();
        assertEquals("decision", saved.decisionProviderUsage());
        assertEquals("judge", saved.decisionProviderCode());
        assertEquals("jev-latest", saved.decisionModelCode());
        assertEquals("body-model", saved.modelCode());
        assertEquals("Minecraft 建筑", saved.participation().interests());
        assertEquals(0.4, saved.participation().probabilityMax());
        assertFalse(saved.participation().fallbackToChatOnFailure());
    }

    @Test void invalidParticipationModelsAndProbabilitiesCannotBeSaved() {
        var service = new AiChatbotPolicyService(new ChatbotTestSupport.Documents());
        for (var settings : List.of(Map.of("providerUsage", "decision"), Map.of("providerCode", "judge"),
                Map.of("providerUsage", "unknown"), Map.of("probabilityMin", 0.8, "probabilityMax", 0.2),
                Map.of("probabilityMax", Double.NaN), Map.of("contextCharBudget", 3999))) {
            var policy = ChatbotTestSupport.policy(Map.of("conversation", Map.of("participation", settings)));
            assertThrows(IllegalArgumentException.class, () -> service.save(policy));
        }
    }

    @Test void automaticNaturalRepliesRespectCooldownAndOnlyExplicitMentionsBypassIt() {
        var service = new AiChatbotPolicyService(new ChatbotTestSupport.Documents());
        var policy = ChatbotTestSupport.policy(Map.of("conversation", Map.of("mode", "NATURAL"), "hourlyReplyLimit", 2, "cooldownSeconds", 120));
        long now = 1800000000000L;
        service.recordReply(policy, now);
        assertFalse(service.allowReply(policy, now + 3000, false));
        assertFalse(service.allowConversation(policy, now + 3000, false));
        assertEquals("COOLDOWN", service.conversationBlockReason(policy, now + 3000, false));
        assertTrue(service.allowConversation(policy, now + 3000, true));
        assertTrue(service.allowConversation(policy, now + 121000, false));
        service.recordReply(policy, now + 3000);
        assertFalse(service.allowConversation(policy, now + 6000, false));
        var quiet = ChatbotTestSupport.policy(Map.of("quietHoursStart", "00:00", "quietHoursEnd", "00:00"));
        assertFalse(service.allowConversation(quiet, now + 6000, true));
    }

    @Test void triggerProtectionRoundTripsAndLegacyPoliciesHaveNoBuiltinKeywords() {
        var documents = new ChatbotTestSupport.Documents();
        var service = new AiChatbotPolicyService(documents);
        var policy = ChatbotTestSupport.policy(Map.of("conversation", Map.of("protection", Map.of(
                "enabled", true, "protectGroupOwner", true, "ownerUserIds", List.of("owner-id"), "keywords", List.of("保护称呼")))));
        service.save(policy);
        assertEquals(policy.conversation().protection(), service.get("connection", "group").conversation().protection());
        assertTrue(service.get("new", "group").conversation().protection().keywords().isEmpty());
        assertFalse(service.get("new", "group").conversation().protection().enabled());
    }

    private static final class InMemoryDocuments implements PluginDocumentStore {
        private final Map<String, Map<String, Object>> values = new HashMap<>();

        @Override
        public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
            Map<String, Object> copy = new HashMap<>(document);
            values.put(collection + ":" + id, copy);
            return copy;
        }

        @Override
        public Optional<Map<String, Object>> findById(String collection, String id) {
            return Optional.ofNullable(values.get(collection + ":" + id));
        }

        @Override public List<Map<String, Object>> findAll(String collection, int page, int size) { return List.of(); }
        @Override public List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) { return List.of(); }
        @Override public long count(String collection) { return 0; }
        @Override public void delete(String collection, String id) { values.remove(collection + ":" + id); }
    }
}
