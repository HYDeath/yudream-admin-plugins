package online.yudream.base.plugin.registrationreview.support;

import online.yudream.base.plugin.bilibilitriple.api.BilibiliTripleApi;
import online.yudream.base.plugin.spi.core.PluginContext;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 时钟必须在取到证据之后读取：查询期间刚完成的核验不能被当作「未来」时间拒绝。 */
class BilibiliLocatorTest {

    private static PluginContext context(BilibiliTripleApi api) {
        return (PluginContext) Proxy.newProxyInstance(BilibiliLocatorTest.class.getClassLoader(),
                new Class<?>[]{PluginContext.class}, (p, m, a) -> switch (m.getName()) {
                    case "dependencyAvailable" -> true;
                    case "service" -> Optional.of(api);
                    default -> throw new UnsupportedOperationException(m.getName());
                });
    }

    private static BilibiliTripleApi api(long verifiedOffset, long ttl, boolean slow) {
        return new BilibiliTripleApi() {
            public boolean enabled() { return true; }
            public Optional<Evidence> evidence(String userId) {
                if (slow) {
                    try { Thread.sleep(5); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
                long now = System.currentTimeMillis();
                return Optional.of(new Evidence(userId, "100001", "BV1TEST00001", now + verifiedOffset, now + ttl));
            }
        };
    }

    @Test
    void evidenceVerifiedDuringLookupIsAccepted() {
        // 证据时间戳晚于调用 evidence() 之前的时刻（查询耗时 5ms）；旧实现必然拒绝
        var proof = BilibiliLocator.evidence(context(api(0, 60_000, true)), "42");
        assertTrue(proof.isPresent());
        assertEquals("BV1TEST00001", proof.get().bvid());
    }

    @Test
    void futureOrExpiredEvidenceIsStillRejected() {
        assertTrue(BilibiliLocator.evidence(context(api(60_000, 120_000, false)), "42").isEmpty());
        assertTrue(BilibiliLocator.evidence(context(api(-120_000, -60_000, false)), "42").isEmpty());
    }

    @Test
    void evidenceForAnotherUserIsRejected() {
        BilibiliTripleApi other = new BilibiliTripleApi() {
            public boolean enabled() { return true; }
            public Optional<Evidence> evidence(String userId) {
                long now = System.currentTimeMillis();
                return Optional.of(new Evidence("other", "100001", "BV1TEST00001", now - 1000, now + 60_000));
            }
        };
        assertTrue(BilibiliLocator.evidence(context(other), "42").isEmpty());
    }
}
