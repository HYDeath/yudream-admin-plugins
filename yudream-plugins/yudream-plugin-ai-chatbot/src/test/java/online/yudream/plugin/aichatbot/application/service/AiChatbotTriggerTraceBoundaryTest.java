package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.annotation.PluginFrontend;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.plugin.aichatbot.bootstrap.AiChatbotPlugin;
import online.yudream.plugin.aichatbot.interfaces.controller.AiChatbotTriggerTraceController;
import online.yudream.plugin.aichatbot.interfaces.http.AiChatbotTriggerTraceHttpFacade;
import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotTriggerTraceBoundaryTest {
    @Test void allTraceRoutesAndEndpointsRequireTheManagementPermission() {
        var endpoints = Arrays.stream(AiChatbotTriggerTraceController.class.getDeclaredMethods())
                .map(method -> method.getAnnotation(PluginHttpEndpoint.class)).filter(java.util.Objects::nonNull).toList();
        assertEquals(2, endpoints.size());
        endpoints.forEach(endpoint -> {
            assertEquals("GET", endpoint.method());
            assertTrue(endpoint.path().startsWith("/admin/"));
            assertEquals(AiChatbotPlugin.MANAGE_PERMISSION, endpoint.permission());
        });
        var routes = Arrays.stream(AiChatbotPlugin.class.getAnnotation(PluginFrontend.class).routes())
                .filter(route -> route.path().contains("/trigger-trace")).toList();
        assertEquals(2, routes.size());
        routes.forEach(route -> assertEquals(AiChatbotPlugin.MANAGE_PERMISSION, route.permission()));
        assertTrue(routes.stream().filter(route -> route.component().equals("ai-chatbot/TriggerTraceDetail")).findFirst().orElseThrow().hideInMenu());
    }

    @Test void rejectsMalformedPagingAndTimeBoundsInsteadOfIgnoringThem() {
        var http = new AiChatbotTriggerTraceHttpFacade(new AiChatbotTriggerTraceService(new ChatbotTestSupport.Documents()));
        for (var query : List.of(Map.of("page", List.of("invalid")), Map.of("from", List.of("invalid")),
                Map.of("from", List.of("200"), "to", List.of("100")))) {
            var request = new PluginHttpRequest("GET", "/admin/trigger-traces", Map.of(), query, null, null);
            assertThrows(IllegalArgumentException.class, () -> http.page(request));
        }
        var missing = new PluginHttpRequest("GET", "/admin/trigger-trace", Map.of(), Map.of("id", List.of("missing")), null, null);
        assertThrows(IllegalArgumentException.class, () -> http.detail(missing));
    }
}
