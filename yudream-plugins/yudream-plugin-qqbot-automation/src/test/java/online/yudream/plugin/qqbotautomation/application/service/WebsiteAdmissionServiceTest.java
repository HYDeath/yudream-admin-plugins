package online.yudream.plugin.qqbotautomation.application.service;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WebsiteAdmissionServiceTest {
    @Test
    void disabledOwnerIsRejectedOnlyWhenGroupIdentityIsVerified() {
        assertEquals(JoinVerificationService.Decision.REJECT, apply("DISABLED", "qa-group"));
        assertEquals(JoinVerificationService.Decision.UNDECIDED, apply("DISABLED", "different-group"));
        assertEquals(JoinVerificationService.Decision.UNDECIDED, apply(null, "qa-group"));
    }

    private static JoinVerificationService.Decision apply(String status, String group) {
        var identity = new PluginMessagingIdentity("official", "member_openid", "qa-member", "qa-app", group, "qa-bot");
        var owner = new PluginUserProfile(382930415788367872L, "YGNova29264", null, null, null, null, null, status);
        var users = stub(PluginUserService.class, (p, method, args) -> switch (method.getName()) {
            case "findByMessagingIdentity" -> Optional.of(owner);
            case "listMessagingIdentities" -> List.of(identity);
            default -> throw new AssertionError(method);
        });
        var framework = stub(FrameworkServices.class, (p, method, args) -> {
            if (method.getName().equals("users")) return users;
            throw new AssertionError(method);
        });
        var context = stub(PluginContext.class, (p, method, args) -> switch (method.getName()) {
            case "framework" -> framework;
            case "dependencyAvailable" -> true;
            default -> throw new AssertionError(method);
        });
        var event = new PluginEvent("", "group_request", "official", "qa-member", "qa-group", "", null, null,
                Map.of("protocol", "official", "appId", "qa-app"), "GROUP_JOIN_REQUEST", Map.of(),
                "qa-bot", "qa-self", "qa-request");
        return new WebsiteAdmissionService(context).apply(event);
    }

    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
