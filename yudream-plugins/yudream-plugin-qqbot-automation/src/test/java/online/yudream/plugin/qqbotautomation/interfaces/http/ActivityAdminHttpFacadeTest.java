package online.yudream.plugin.qqbotautomation.interfaces.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.plugin.qqbotautomation.application.service.ActivityTestSupport;
import online.yudream.plugin.qqbotautomation.application.service.GroupAliasService;
import online.yudream.plugin.qqbotautomation.bootstrap.QqbotAutomationPlugin;
import online.yudream.plugin.qqbotautomation.interfaces.controller.ActivityAdminController;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static online.yudream.plugin.qqbotautomation.application.service.ActivityTestSupport.event;
import static org.junit.jupiter.api.Assertions.*;

class ActivityAdminHttpFacadeTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void rejectsUnsupportedConnectionsAndGroupsOutsideTheChosenConnection() {
        try (var f = new ActivityTestSupport()) {
            var http = facade(f);
            assertThrows(IllegalArgumentException.class, () -> http.members(request("other", "100", "")));
            assertEquals(200, http.members(request("official", "100", "")).status());
            assertThrows(IllegalArgumentException.class, () -> http.members(request("a", "404", "")));
            assertThrows(IllegalArgumentException.class, () -> http.sync(request("a", "100", "{\"connectionId\":\"b\",\"channelId\":\"404\"}")));
        }
    }

    @Test void longMemberIdsStayStringsInTheHttpPayloadAndDoNotCrossConnections() throws Exception {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.service.handle(event("a", "100", "9007199254740993", "group"));
            var response = json.valueToTree(facade(f).members(request("a", "100", "")).body());
            assertTrue(response.at("/records/0/id").isTextual());
            assertEquals("9007199254740993", response.at("/records/0/id").asText());
            var other = json.valueToTree(facade(f).members(request("b", "100", "")).body());
            assertEquals(0, other.get("total").asInt());
        }
    }

    @Test void whitelistOnlyAcceptsMembersFromTheSelectedScope() throws Exception {
        try (var f = new ActivityTestSupport()) {
            f.enable("a", "100"); f.service.handle(event("a", "100", "1", "group"));
            var known = f.policy("a", "100", true, true, List.of("1"), "09:00", "UTC");
            assertEquals(200, facade(f).savePolicy(request("a", "100", json.writeValueAsString(known))).status());
            var other = f.policy("b", "100", true, true, List.of("1"), "09:00", "UTC");
            String body = json.writeValueAsString(other);
            assertThrows(IllegalArgumentException.class, () -> facade(f).savePolicy(request("b", "100", body)));
        }
    }

    @Test void allActivityEndpointsDeclareTheirActionPermissionAndAdminPath() {
        int count = 0;
        for (var method : ActivityAdminController.class.getDeclaredMethods()) {
            var endpoint = method.getAnnotation(PluginHttpEndpoint.class);
            assertNotNull(endpoint, method.getName());
            assertTrue(endpoint.path().startsWith("/admin/activity/"));
            assertFalse(endpoint.permission().isBlank());
            if (endpoint.method().equals("GET")) assertEquals(QqbotAutomationPlugin.ACTIVITY_VIEW_PERMISSION, endpoint.permission());
            else if (method.getName().equals("clear")) assertEquals(QqbotAutomationPlugin.ACTIVITY_PURGE_PERMISSION, endpoint.permission());
            else if (Set.of("broadcast", "reset").contains(method.getName())) assertEquals(QqbotAutomationPlugin.ACTIVITY_SEND_PERMISSION, endpoint.permission());
            else assertEquals(QqbotAutomationPlugin.ACTIVITY_EDIT_PERMISSION, endpoint.permission());
            assertNotEquals(QqbotAutomationPlugin.ACTIVITY_USE_PERMISSION, endpoint.permission());
            count++;
        }
        assertTrue(count > 0);
    }

    private ActivityAdminHttpFacade facade(ActivityTestSupport f) {
        return new ActivityAdminHttpFacade(f.policies, f.service, f.directory, new GroupAliasService(f.documents, f.framework));
    }

    private PluginHttpRequest request(String connection, String group, String body) {
        return new PluginHttpRequest("GET", "/admin/activity/members", Map.of(),
                Map.of("connectionId", List.of(connection), "channelId", List.of(group)), body, null);
    }
}
