package online.yudream.base.plugin.geetest.application;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 风控：按来源 IP 累计失败次数，超阈值后临时封禁。
 *
 * <p>计数按滑动窗口近似实现——文档里存「窗口起点 + 次数」，窗口过期即重置。
 * 封禁只在插件侧判定（注册验证端点与拦截器都查），不依赖宿主。</p>
 */
public class GeetestRiskService {

    public static final String COLLECTION = "geetest_risk";

    private final PluginDocumentStore documents;

    public GeetestRiskService(PluginDocumentStore documents) {
        this.documents = documents;
    }

    /** 是否处于封禁期。封禁未到期返回剩余秒数。 */
    public long bannedSeconds(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) {
            return 0;
        }
        Map<String, Object> doc = documents.findById(COLLECTION, key(clientIp)).orElse(null);
        if (doc == null) {
            return 0;
        }
        long bannedUntil = number(doc.get("bannedUntilMillis"));
        long now = System.currentTimeMillis();
        if (bannedUntil > now) {
            return (bannedUntil - now) / 1000 + 1;
        }
        return 0;
    }

    /**
     * 记录一次失败；达到阈值则进入封禁。
     *
     * @return 本次之后是否已封禁
     */
    public boolean recordFailure(String clientIp, int maxFailures, int banMinutes, int windowMinutes) {
        if (clientIp == null || clientIp.isBlank()) {
            return false;
        }
        String id = key(clientIp);
        long now = System.currentTimeMillis();
        long windowMillis = windowMinutes * 60_000L;
        Map<String, Object> doc = documents.findById(COLLECTION, id).orElse(null);

        Map<String, Object> next = new LinkedHashMap<>();
        long windowStart = doc == null ? now : number(doc.get("windowStartMillis"));
        long failures = doc == null ? 0 : number(doc.get("failures"));
        if (doc == null || now - windowStart > windowMillis) {
            windowStart = now;
            failures = 0;
        }
        failures += 1;
        next.put("clientIp", clientIp);
        next.put("windowStartMillis", windowStart);
        next.put("failures", failures);
        next.put("lastFailureMillis", now);
        boolean banned = failures >= maxFailures;
        next.put("bannedUntilMillis", banned ? now + banMinutes * 60_000L : number(doc == null ? null : doc.get("bannedUntilMillis")));
        documents.save(COLLECTION, id, next);
        return banned;
    }

    /** 成功一次即清空该 IP 的失败计数（避免正常用户被历史失败拖累）。 */
    public void reset(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) {
            return;
        }
        documents.delete(COLLECTION, key(clientIp));
    }

    public long failures(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) {
            return 0;
        }
        return documents.findById(COLLECTION, key(clientIp))
                .map(doc -> number(doc.get("failures")))
                .orElse(0L);
    }

    private static String key(String clientIp) {
        // IP 作为文档 id 时替换掉冲突字符
        return clientIp.replaceAll("[^0-9a-zA-Z.:_-]", "_");
    }

    private static long number(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return value == null ? 0L : Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
