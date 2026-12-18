package online.yudream.base.plugin.registrationreview.support;

import java.util.Optional;
import online.yudream.base.plugin.bilibilitriple.api.BilibiliTripleApi;
import online.yudream.base.plugin.spi.core.PluginContext;

/** Optional provider types are resolved only when the declared dependency is enabled. */
public final class BilibiliLocator {
    private BilibiliLocator() { }
    public record Proof(String mid, String bvid, long verifiedAt) { }
    /** 审核列表里显示的 B 站账号；插件未启用或版本较旧时为空。 */
    public static Optional<java.util.Map<String, Object>> profile(PluginContext context, String mid) {
        if (mid == null || mid.isBlank() || !context.dependencyAvailable("bilibili-triple")) return Optional.empty();
        try {
            return context.service("bilibili-triple", BilibiliTripleApi.class).flatMap(api -> api.profile(mid))
                    .map(p -> java.util.Map.of("mid", p.mid(), "name", p.name(), "avatar", p.avatar(), "conflict", p.conflict()));
        } catch (LinkageError | RuntimeException e) { return Optional.empty(); }
    }
    /** 把申请记录里的 UID 补进三连插件的永久登记；重复执行没有副作用。 */
    public static void importVerified(PluginContext context, String userId, String mid, long verifiedAt) {
        if (mid == null || mid.isBlank() || !context.dependencyAvailable("bilibili-triple")) return;
        try { context.service("bilibili-triple", BilibiliTripleApi.class).ifPresent(api -> api.importVerified(userId, mid, verifiedAt)); }
        catch (LinkageError | RuntimeException e) {
            System.getLogger("registration-review").log(System.Logger.Level.WARNING, "B 站 UID 补录未完成: {0}", e.getClass().getSimpleName());
        }
    }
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
