package online.yudream.plugin.aichatbot.interfaces.http;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotGroupPolicy;
import online.yudream.plugin.aichatbot.application.service.AiChatbotPolicyService;
import online.yudream.plugin.aichatbot.application.service.ChatbotTestSupport;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AiChatbotGroupPolicyHttpTest {
    @Test void legacyClientDefaultsChatOnAndNewClientCanSaveAndReadItBack() throws Exception {
        var policies = new AiChatbotPolicyService(new ChatbotTestSupport.Documents());
        var facade = new AiChatbotHttpFacade(policies, null, null, null, null, null);
        Map<String, Object> body = ChatbotTestSupport.JSON.convertValue(AiChatbotGroupPolicy.defaults("connection", "group"), Map.class);
        body.remove("chatEnabled");
        var legacy = (AiChatbotGroupPolicy) facade.save(request(body)).body();
        assertTrue(legacy.chatEnabled());
        body.put("chatEnabled", false);
        facade.save(request(body));
        var response = facade.policy(new PluginHttpRequest("GET", "/policy", Map.of(),
                Map.of("connectionId", List.of("connection"), "channelId", List.of("group")), "", null));
        var policy = (AiChatbotGroupPolicy) response.body();
        assertFalse(policy.chatEnabled()); assertTrue(policy.enabled());
    }

    @Test void batchSaveAppliesChatSwitchToSelectedGroupsOnly() throws Exception {
        var policies = new AiChatbotPolicyService(new ChatbotTestSupport.Documents());
        var facade = new AiChatbotHttpFacade(policies, null, null, null, null, null);
        var policy = new LinkedHashMap<String, Object>(ChatbotTestSupport.JSON.convertValue(
                AiChatbotGroupPolicy.defaults("template", "template"), Map.class));
        policy.put("chatEnabled", false);
        facade.saveBatch(request(Map.of("connectionIds", List.of("a", "b"), "channelIds", List.of("one", "two"), "policy", policy)));
        for (String connection : List.of("a", "b")) for (String group : List.of("one", "two")) {
            assertFalse(policies.get(connection, group).chatEnabled());
            assertTrue(policies.get(connection, group).enabled());
        }
        assertTrue(policies.get("a", "unselected").chatEnabled());
        assertTrue(policies.get("unselected", "one").chatEnabled());
    }

    private PluginHttpRequest request(Object body) throws Exception {
        return new PluginHttpRequest("POST", "/policy", Map.of(), Map.of(), ChatbotTestSupport.JSON.writeValueAsString(body), null);
    }
}
