package online.yudream.base.plugin.geetest.application;

import online.yudream.base.plugin.geetest.domain.GeetestSettings;
import online.yudream.base.plugin.geetest.domain.GeetestTicket;
import online.yudream.base.plugin.spi.system.auth.ExtensionVeto;
import online.yudream.base.plugin.spi.system.auth.RegisterAttempt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 注册门禁：票据核销、离线降级放行、未开启时零干扰。 */
class GeetestRegisterGuardTest {

    private static final String USERNAME = "alice";
    private static final String EMAIL = "alice@example.com";

    private MemoryDocumentStore documents;
    private StubSettingsService settings;
    private GeetestTicketService tickets;
    private GeetestRegisterGuard guard;

    @BeforeEach
    void setUp() {
        documents = new MemoryDocumentStore();
        settings = new StubSettingsService(documents);
        tickets = new GeetestTicketService(documents);
        guard = new GeetestRegisterGuard(settings, tickets, new GeetestRiskService(documents));
    }

    @Test
    void disabledPluginDoesNotBlockRegistration() {
        settings.current = GeetestSettings.defaults();
        assertEquals(ExtensionVeto.allow().allowed(), guard.onBeforeRegister(attempt(USERNAME, EMAIL)).allowed());
    }

    @Test
    void missingTicketIsRejectedWithReadableMessage() {
        settings.current = onlineSettings();
        ExtensionVeto veto = guard.onBeforeRegister(attempt(USERNAME, EMAIL));
        assertFalse(veto.allowed());
        assertTrue(veto.reason().contains("人机验证"));
    }

    @Test
    void freshTicketAllowsExactlyOnce() {
        settings.current = onlineSettings();
        tickets.issue(GeetestTicket.subjectKey(USERNAME, EMAIL),
                GeetestTicket.MODE_ONLINE, "127.0.0.1", "junit", 300, "verified");

        assertTrue(guard.onBeforeRegister(attempt(USERNAME, EMAIL)).allowed());

        ExtensionVeto second = guard.onBeforeRegister(attempt(USERNAME, EMAIL));
        assertFalse(second.allowed());
        assertTrue(second.reason().contains("已被使用"), second.reason());
    }

    @Test
    void ticketBoundToAccountNotShareableAcrossUsers() {
        settings.current = onlineSettings();
        tickets.issue(GeetestTicket.subjectKey(USERNAME, EMAIL),
                GeetestTicket.MODE_ONLINE, "127.0.0.1", "junit", 300, "verified");

        assertFalse(guard.onBeforeRegister(attempt("mallory", "mallory@example.com")).allowed());
    }

    @Test
    void ticketForSameUsernameDifferentEmailIsRejected() {
        settings.current = onlineSettings();
        tickets.issue(GeetestTicket.subjectKey(USERNAME, EMAIL),
                GeetestTicket.MODE_ONLINE, "127.0.0.1", "junit", 300, "verified");

        assertFalse(guard.onBeforeRegister(attempt(USERNAME, "other@example.com")).allowed());
    }

    @Test
    void degradedTicketStillAllowsRegistration() {
        settings.current = onlineSettings();
        tickets.issue(GeetestTicket.subjectKey(USERNAME, EMAIL),
                GeetestTicket.MODE_DEGRADED, "127.0.0.1", "junit", 300, "geetest_unavailable");

        assertTrue(guard.onBeforeRegister(attempt(USERNAME, EMAIL)).allowed());
    }

    @Test
    void offlineOnlyModeRequiresTicket() {
        settings.current = offlineSettings();
        assertFalse(guard.onBeforeRegister(attempt(USERNAME, EMAIL)).allowed());

        tickets.issue(GeetestTicket.subjectKey(USERNAME, EMAIL),
                GeetestTicket.MODE_OFFLINE, "127.0.0.1", "junit", 300, "verified");
        assertTrue(guard.onBeforeRegister(attempt(USERNAME, EMAIL)).allowed());
    }

    @Test
    void expiredTicketIsRejected() {
        settings.current = onlineSettings();
        String key = GeetestTicket.subjectKey(USERNAME, EMAIL);
        tickets.issue(key, GeetestTicket.MODE_ONLINE, "127.0.0.1", "junit", 300, "verified");
        documents.findById(GeetestTicketService.COLLECTION, key).ifPresent(doc -> {
            doc.put("expiresAtMillis", System.currentTimeMillis() - 1);
            documents.save(GeetestTicketService.COLLECTION, key, doc);
        });

        ExtensionVeto veto = guard.onBeforeRegister(attempt(USERNAME, EMAIL));
        assertFalse(veto.allowed());
        assertTrue(veto.reason().contains("过期"), veto.reason());
    }

    @Test
    void blankUsernameIsRejectedWhenEnabled() {
        settings.current = onlineSettings();
        assertFalse(guard.onBeforeRegister(attempt("", EMAIL)).allowed());
    }

    private static RegisterAttempt attempt(String username, String email) {
        return new RegisterAttempt(username, username, email, Map.of());
    }

    private static GeetestSettings onlineSettings() {
        return new GeetestSettings(true, "captcha-id", true, false, true, 5, 30,
                Set.of(), Set.of(), 1_000, 1, GeetestSettings.DEFAULT_ENDPOINT, 300, 30);
    }

    private static GeetestSettings offlineSettings() {
        return new GeetestSettings(true, "", false, true, true, 5, 30,
                Set.of(), Set.of(), 1_000, 1, GeetestSettings.DEFAULT_ENDPOINT, 300, 30);
    }

    /**
     * 测试替身：直接持有当前配置，避免每次门禁调用都读库；
     * 密钥固定存在以模拟「已配置私钥」。
     */
    static final class StubSettingsService extends GeetestSettingsService {

        GeetestSettings current = GeetestSettings.defaults();

        StubSettingsService(MemoryDocumentStore documents) {
            super(documents, new StubSecretStore());
        }

        @Override
        public GeetestSettings load() {
            return current;
        }

        @Override
        public Optional<String> captchaKey() {
            return Optional.of("test-key");
        }
    }

    static final class StubSecretStore implements online.yudream.base.plugin.spi.system.secret.PluginSecretStore {

        private final Map<String, byte[]> values = new LinkedHashMap<>();

        @Override
        public void put(String key, byte[] secret) {
            values.put(key, secret);
        }

        @Override
        public Optional<byte[]> get(String key) {
            return Optional.ofNullable(values.get(key));
        }

        @Override
        public boolean delete(String key) {
            return values.remove(key) != null;
        }

        String asText(String key) {
            byte[] value = values.get(key);
            return value == null ? null : new String(value, StandardCharsets.UTF_8);
        }
    }
}
