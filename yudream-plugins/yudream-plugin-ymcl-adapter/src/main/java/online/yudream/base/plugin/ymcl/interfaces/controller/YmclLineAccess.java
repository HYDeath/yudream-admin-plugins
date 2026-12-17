package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.registrationreview.api.RegistrationReviewApi;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 多线路可见性：服务器的非公开（备用）线路只下发给「已登录且入服审核已批准」的玩家与发布管理员，
 * 其余调用方（未登录、未审核、审核插件不可用）只拿到公开线路——失效关闭，备用线路不会顺手暴露给攻击者。
 * 审核结论按用户缓存 60 秒（admission 需扫描申请记录）。本类是适配器里唯一 import registration-review API 的地方，
 * 类型经 softdepend 委托按需解析。
 */
final class YmclLineAccess {

    private static final long TTL_MILLIS = 60_000L;
    private static final int MAX_CACHE = 10_000;
    private static final Map<Long, long[]> CACHE = new ConcurrentHashMap<>();

    private YmclLineAccess() {
    }

    static boolean allLines(PluginContext context, PluginPrincipal principal) {
        if (principal == null || principal.userId() == null) {
            return false;
        }
        if (principal.hasPermission(YmclAdapterPlugin.PUBLISH_PERMISSION)) {
            return true;
        }
        long now = System.currentTimeMillis();
        long[] hit = CACHE.get(principal.userId());
        if (hit != null && hit[0] > now) {
            return hit[1] == 1L;
        }
        boolean approved = approved(context, String.valueOf(principal.userId()));
        if (CACHE.size() >= MAX_CACHE) {
            CACHE.clear();
        }
        CACHE.put(principal.userId(), new long[] {now + TTL_MILLIS, approved ? 1L : 0L});
        return approved;
    }

    private static boolean approved(PluginContext context, String userId) {
        try {
            if (context == null || !context.dependencyAvailable("registration-review")) {
                return false;
            }
            return context.service("registration-review", RegistrationReviewApi.class)
                    .flatMap(api -> api.admission(userId))
                    .map(RegistrationReviewApi.Admission::approved)
                    .orElse(false);
        } catch (LinkageError | RuntimeException error) {
            return false;
        }
    }
}
