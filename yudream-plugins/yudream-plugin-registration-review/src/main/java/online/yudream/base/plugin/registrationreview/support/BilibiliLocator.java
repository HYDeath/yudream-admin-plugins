package online.yudream.base.plugin.registrationreview.support;

import java.util.Optional;
import online.yudream.base.plugin.bilibilitriple.api.BilibiliTripleApi;
import online.yudream.base.plugin.spi.core.PluginContext;

/** Optional provider types are resolved only when the declared dependency is enabled. */
public final class BilibiliLocator {
    private BilibiliLocator() { }
    public record Proof(String mid, String bvid, long verifiedAt) { }
    public static boolean available(PluginContext context) {
        if (!context.dependencyAvailable("bilibili-triple")) return false;
        try { return context.service("bilibili-triple", BilibiliTripleApi.class).map(BilibiliTripleApi::enabled).orElse(false); }
        catch (LinkageError e) { return false; }
    }
    public static Optional<Proof> evidence(PluginContext context, String userId) {
        if (!available(context)) return Optional.empty();
        Optional<BilibiliTripleApi.Evidence> found = context.service("bilibili-triple", BilibiliTripleApi.class)
                .flatMap(api -> api.evidence(userId));
        // 取证据之后再读时钟：先读 now 时，查询期间（或同一毫秒内）刚写入的核验会被误判为「未来」而拒绝。
        long now = System.currentTimeMillis();
        return found
                .filter(e -> userId != null && userId.equals(e.userId()) && e.verifiedAt() > 0
                        && e.verifiedAt() <= now && now < e.expiresAt()
                        && e.mid() != null && !e.mid().isBlank() && e.bvid() != null && !e.bvid().isBlank())
                .map(e -> new Proof(e.mid(), e.bvid(), e.verifiedAt()));
    }
}
