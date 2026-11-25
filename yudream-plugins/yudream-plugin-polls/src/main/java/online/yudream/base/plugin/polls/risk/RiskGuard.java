package online.yudream.base.plugin.polls.risk;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.polls.application.SettingsService;
import online.yudream.base.plugin.polls.domain.DocValues;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * 统一风控守卫（插件内通用，不绑定投票业务）。
 *
 * <p>状态落在 {@code polls_risk} 集合，两种文档：</p>
 * <pre>
 * 用户维度：{ action, subject, day, dayCount, lastAt, hits: [{ at }] }
 * IP 维度：{ action, subject:"ip:1.2.3.4", day, dayCount, lastAt }
 * </pre>
 *
 * <p>窗口限频与冷却从 hits 派生，每日额度用 day + dayCount，避免多组计数器互相漂移。
 * 判定只返回 {@link RiskDecision}，不改业务状态；通过后由 {@link #rollback} 支持业务失败回滚。</p>
 */
public final class RiskGuard {
    public static final String COLLECTION = "polls_risk";
    private static final long DAY_MILLIS = 24L * 60 * 60 * 1000;

    private final PluginDocumentStore documents;
    private final SettingsService settings;

    public RiskGuard(PluginDocumentStore documents, SettingsService settings) {
        this.documents = documents;
        this.settings = settings;
    }

    public RiskAction voteAction() {
        return RiskAction.vote(settings.riskVoteWindowSeconds(), settings.riskVoteWindowMax(),
                settings.riskVoteDailyQuota(), settings.riskVoteCooldownSeconds(),
                settings.riskIpDailyQuota());
    }

    public RiskAction proposeAction() {
        return RiskAction.propose(0, 0, settings.riskProposeDailyQuota(),
                settings.riskProposeCooldownSeconds(), settings.riskIpDailyQuota());
    }

    /** 黑名单预检：不记账，供页面加载时判断当前网络是否被限制。 */
    public RiskDecision precheck(String ip) {
        if (!settings.riskEnabled()) {
            return RiskDecision.allow();
        }
        String normalized = normalizeIp(ip);
        if (normalized.isEmpty()) {
            return RiskDecision.allow();
        }
        for (String rule : settings.riskIpBlacklist()) {
            if (IpRules.matches(rule, normalized)) {
                return RiskDecision.deny("ip_blacklist", "当前网络环境已被限制参与投票");
            }
        }
        return RiskDecision.allow();
    }

    /**
     * 判定并记账。allowed=true 表示本次命中已计入窗口/额度/冷却；
     * 业务后续失败时应调用 {@link #rollback(RiskAction, String)} 还原一次命中。
     */
    public RiskDecision check(RiskAction action, String subject, String ip) {
        if (!settings.riskEnabled()) {
            return RiskDecision.allow();
        }
        String key = subject == null ? "" : subject.trim();
        if (key.isEmpty()) {
            return RiskDecision.allow();
        }
        long now = System.currentTimeMillis();
        String normalizedIp = normalizeIp(ip);
        RiskDecision pre = precheck(normalizedIp);
        if (!pre.allowed()) {
            return pre;
        }

        Map<String, Object> state = documents.findById(COLLECTION, userKey(action, key)).orElse(Map.of());
        List<Long> hits = readHits(state);
        long lastAt = DocValues.lng(state, "lastAt");
        long currentDay = LocalDate.now().toEpochDay();
        long storedDay = DocValues.lng(state, "day");
        long dayCount = storedDay == currentDay ? DocValues.lng(state, "dayCount") : 0;

        if (action.usesCooldown() && lastAt > 0) {
            long elapsed = now - lastAt;
            long cooldownMillis = action.cooldownSeconds() * 1000L;
            if (elapsed < cooldownMillis) {
                long wait = Math.max(1, (cooldownMillis - elapsed + 999) / 1000);
                return RiskDecision.deny("cooldown", "操作过于频繁，请 " + wait + " 秒后再试", wait);
            }
        }

        if (action.usesWindow()) {
            long windowStart = now - action.windowSeconds() * 1000L;
            List<Long> inWindow = hits.stream().filter(at -> at >= windowStart).toList();
            if (inWindow.size() >= action.windowMax()) {
                long oldest = inWindow.stream().mapToLong(Long::longValue).min().orElse(now);
                long wait = Math.max(1, (oldest + action.windowSeconds() * 1000L - now + 999) / 1000);
                return RiskDecision.deny("window", "操作过于频繁，请 " + wait + " 秒后再试", wait);
            }
        }

        if (action.usesDailyQuota() && dayCount >= action.dailyQuota()) {
            long tomorrow = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault())
                    .toInstant().toEpochMilli();
            return RiskDecision.deny("daily_quota", "今日参与次数已达上限，请明天再试",
                    Math.max(1, (tomorrow - now) / 1000));
        }

        if (action.usesIpQuota() && !normalizedIp.isEmpty()) {
            long ipCount = ipCountToday(action.code(), normalizedIp, currentDay);
            if (ipCount >= action.ipDailyQuota()) {
                return RiskDecision.deny("ip_quota", "同一网络下参与次数过多，请稍后再试");
            }
            recordIp(action.code(), normalizedIp, currentDay, ipCount + 1, now);
        }

        hits.add(now);
        long retainMillis = Math.max(action.windowSeconds(), 3600L) * 1000L;
        List<Long> retained = hits.stream().filter(at -> at >= now - retainMillis).toList();
        saveUserState(action, key, retained, currentDay, dayCount + 1, now);
        return RiskDecision.allow();
    }

    /** 业务失败时撤销最近一次命中；冷却时间保留（失败请求也计入冷却，防止借失败重试绕过）。 */
    public void rollback(RiskAction action, String subject) {
        String key = subject == null ? "" : subject.trim();
        if (key.isEmpty()) {
            return;
        }
        Map<String, Object> state = documents.findById(COLLECTION, userKey(action, key)).orElse(Map.of());
        List<Long> hits = readHits(state);
        if (!hits.isEmpty()) {
            hits.remove(hits.size() - 1);
        }
        long currentDay = LocalDate.now().toEpochDay();
        long storedDay = DocValues.lng(state, "day");
        long dayCount = Math.max(0, (storedDay == currentDay ? DocValues.lng(state, "dayCount") : 0) - 1);
        long lastAt = DocValues.lng(state, "lastAt");
        saveUserState(action, key, hits, currentDay, dayCount, lastAt);
    }

    /** 主体在某动作上的近期命中时间（管理端排障用）。 */
    public List<Long> recentHits(RiskAction action, String subject) {
        return readHits(documents.findById(COLLECTION, userKey(action, subject)).orElse(Map.of()));
    }

    // === 内部 ===

    private void saveUserState(RiskAction action, String subject, List<Long> hits, long day, long dayCount,
                               long lastAt) {
        List<Map<String, Object>> serialized = new ArrayList<>();
        for (Long at : hits) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("at", at);
            serialized.add(item);
        }
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("action", action.code());
        doc.put("subject", subject);
        doc.put("day", day);
        doc.put("dayCount", dayCount);
        doc.put("lastAt", lastAt);
        doc.put("hits", serialized);
        doc.put("updatedAt", System.currentTimeMillis());
        documents.save(COLLECTION, userKey(action, subject), doc);
    }

    private long ipCountToday(String actionCode, String ip, long day) {
        Map<String, Object> doc = documents.findById(COLLECTION, ipKey(actionCode, ip)).orElse(Map.of());
        return DocValues.lng(doc, "day") == day ? DocValues.lng(doc, "dayCount") : 0;
    }

    private void recordIp(String actionCode, String ip, long day, long count, long now) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("action", actionCode);
        doc.put("subject", "ip:" + ip);
        doc.put("day", day);
        doc.put("dayCount", count);
        doc.put("lastAt", now);
        doc.put("hits", List.of());
        doc.put("updatedAt", now);
        documents.save(COLLECTION, ipKey(actionCode, ip), doc);
    }

    private static String userKey(RiskAction action, String subject) {
        return action.code() + ":user:" + subject;
    }

    private static String ipKey(String actionCode, String ip) {
        return actionCode + ":ip:" + ip;
    }

    private static List<Long> readHits(Map<String, Object> state) {
        List<Long> hits = new ArrayList<>();
        for (Map<String, Object> item : DocValues.mapList(state, "hits")) {
            hits.add(DocValues.lng(item, "at"));
        }
        return hits;
    }

    static String normalizeIp(String ip) {
        if (ip == null) {
            return "";
        }
        String value = ip.trim();
        if (value.isEmpty()) {
            return "";
        }
        return value.replace("[", "").replace("]", "").split(",")[0].trim();
    }
}
