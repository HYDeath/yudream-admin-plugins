package online.yudream.base.plugin.registrationreview.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.util.*;
import online.yudream.base.plugin.bilibilitriple.api.BilibiliTripleApi;
import online.yudream.base.plugin.registrationreview.api.RegistrationRevokeListener;
import online.yudream.base.plugin.registrationreview.api.RegistrationRevokeListener.Outcome;
import online.yudream.base.plugin.registrationreview.api.RegistrationRevokeListener.Revocation;
import online.yudream.base.plugin.registrationreview.domain.ReviewStatus;
import online.yudream.base.plugin.registrationreview.infrastructure.*;
import online.yudream.base.plugin.registrationreview.interfaces.ReviewAdminControllerAccess;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** BUG-017：撤销审核后通过扩展点让在线角色下线，下线失败不影响撤销。合成数据。 */
class RevokeEnforcementTest {
    final Map<String, Map<String, Object>> data = new HashMap<>();
    final PluginDocumentStore docs = (PluginDocumentStore) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginDocumentStore.class}, (p, m, a) -> switch (m.getName()) {
                case "save" -> { var copy = new LinkedHashMap<>((Map<String, Object>) a[2]); copy.put("id", a[1]); data.put(a[0] + ":" + a[1], copy); yield copy; }
                case "findById" -> Optional.ofNullable(data.get(a[0] + ":" + a[1]));
                case "findAll" -> data.entrySet().stream().filter(e -> e.getKey().startsWith(a[0] + ":")).map(Map.Entry::getValue)
                        .skip(((int) a[1] - 1L) * (int) a[2]).limit((int) a[2]).toList();
                default -> throw new UnsupportedOperationException(m.getName());
            });
    final BilibiliTripleApi bili = new BilibiliTripleApi() {
        public boolean enabled() { return true; }
        public Optional<Evidence> evidence(String userId) {
            long now = System.currentTimeMillis();
            return Optional.of(new Evidence(userId, "100001", "BV1TEST00001", now, now + 60000));
        }
    };
    final List<RegistrationRevokeListener> registered = new ArrayList<>();
    final PluginContext context = (PluginContext) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginContext.class}, (p, m, a) -> switch (m.getName()) {
                case "dependencyAvailable" -> true;
                case "service" -> Optional.of(bili);
                case "extensions" -> a[0] == RegistrationRevokeListener.class ? List.copyOf(registered) : List.of();
                default -> throw new UnsupportedOperationException(m.getName());
            });

    ReviewService service() {
        SettingsService settings = new SettingsService(docs, new JsonSupport(new ObjectMapper()));
        settings.update(Map.of("mode", "triple", "cooldownSeconds", 0));
        return new ReviewService(context, new ReviewApplicationRepository(docs), settings);
    }

    String approved(ReviewService reviews, String userId) {
        var app = reviews.start(userId, "Synthetic", "triple");
        reviews.approve(app.id(), "99");
        return app.id();
    }

    @Test void revokeNotifiesListenerWithUserAndChineseKickMessage() {
        List<Revocation> seen = new ArrayList<>();
        registered.add(revocation -> { seen.add(revocation);
            return new Outcome("qqrobot", List.of("S1Main@A", "S1Alt@B"), List.of(), ""); });
        var reviews = service();
        String id = approved(reviews, "384254690034065408");
        var decision = reviews.revokeAndEnforce(id, "99", "身份信息不一致");
        assertEquals(ReviewStatus.REJECTED, decision.application().status());
        assertEquals(1, seen.size());
        assertEquals("384254690034065408", seen.getFirst().userId());
        assertEquals(id, seen.getFirst().applicationId());
        assertEquals("身份信息不一致", seen.getFirst().reason());
        assertEquals("你的注册审核已被撤销，请联系管理员", seen.getFirst().kickMessage());
        var report = decision.enforcement().orElseThrow();
        assertTrue(report.ok());
        assertEquals(List.of("S1Main@A", "S1Alt@B"), report.kicked());
    }

    @Test void throwingListenerDoesNotFailRevokeAndIsReported() {
        registered.add(revocation -> { throw new IllegalStateException("bridge offline"); });
        registered.add(revocation -> new Outcome("other", List.of("S1Main@A"), List.of("S1Alt@B：写入失败"), ""));
        var reviews = service();
        String id = approved(reviews, "42");
        var decision = assertDoesNotThrow(() -> reviews.revokeAndEnforce(id, "99", ""));
        assertEquals(ReviewStatus.REJECTED, decision.application().status());
        assertFalse(reviews.admission("42").orElseThrow().approved());
        var report = decision.enforcement().orElseThrow();
        assertFalse(report.ok());
        assertEquals(List.of("S1Main@A"), report.kicked());
        assertTrue(report.failed().contains("S1Alt@B：写入失败"));
        assertTrue(report.failed().stream().anyMatch(row -> row.contains("bridge offline")));
        var view = ReviewAdminControllerAccess.decision(decision);
        assertEquals(true, view.get("success"));
        assertEquals(false, ((Map<?, ?>) view.get("enforcement")).get("ok"));
    }

    @Test void noListenerStillRevokesWithWarning() {
        var reviews = service();
        String id = approved(reviews, "42");
        var report = reviews.revokeAndEnforce(id, "99", "x").enforcement().orElseThrow();
        assertFalse(report.ok());
        assertTrue(report.view().containsKey("warning"));
    }

    @Test void extensionLookupFailureIsSwallowed() {
        var enforcer = new RevocationEnforcer(() -> { throw new UnsupportedOperationException("no registry"); });
        var report = enforcer.enforce(new Revocation("a", "42", "", RegistrationRevokeListener.DEFAULT_KICK_MESSAGE));
        assertFalse(report.ok());
        assertEquals(1, report.failed().size());
    }

    @Test void rejectOfApprovedEnforcesButPlainRejectDoesNot() {
        List<Revocation> seen = new ArrayList<>();
        registered.add(revocation -> { seen.add(revocation); return new Outcome("q", List.of(), List.of(), "角色当前不在线"); });
        var reviews = service();
        String id = approved(reviews, "42");
        var viaReject = reviews.rejectAndEnforce(id, "99", "");
        assertTrue(viaReject.enforcement().isPresent());
        assertEquals(1, seen.size());
        assertEquals(List.of("q：角色当前不在线"), viaReject.enforcement().get().view().get("details"));
        // 撤销后恢复通过、再走普通流程：未通过申请的普通拒绝不触发下线
        var fresh = reviews.start("43", "Synthetic", "triple");
        var plain = reviews.rejectAndEnforce(fresh.id(), "99", "人工复核");
        assertTrue(plain.enforcement().isEmpty());
        assertEquals(1, seen.size());
        assertFalse(ReviewAdminControllerAccess.decision(plain).containsKey("enforcement"));
    }
}
