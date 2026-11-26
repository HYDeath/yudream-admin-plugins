package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.plugin.qqbotautomation.application.dto.ActivityPolicy;
import online.yudream.plugin.qqbotautomation.infrastructure.activity.ActivityStore;

import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public final class ActivityPolicyService {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]+)}");
    private final ActivityStore store;
    private final Map<String, ActivityPolicy> cache = new ConcurrentHashMap<>();

    public ActivityPolicyService(ActivityStore store) { this.store = store; }

    public synchronized ActivityPolicy resolve(String connectionId, String channelId) {
        String scope = ActivityStore.key(connectionId, channelId);
        ActivityPolicy cached = cache.get(scope);
        if (cached != null) return cached;
        ActivityPolicy resolved = store.find(ActivityStore.POLICIES, scope, StoredPolicy.class)
                .map(StoredPolicy::policy).orElseGet(() -> {
                    if (channelId == null || channelId.isBlank()) return ActivityPolicy.defaults(connectionId, "");
                    return resolve(connectionId, "").forGroup(channelId);
                });
        cache.put(scope, resolved);
        return resolved;
    }

    public Map<String, Object> view(String connectionId, String channelId) {
        return Map.of("policy", resolve(connectionId, channelId), "inherited", !channelId.isBlank()
                && store.find(ActivityStore.POLICIES, ActivityStore.key(connectionId, channelId), StoredPolicy.class).isEmpty());
    }

    public synchronized ActivityPolicy save(ActivityPolicy input) {
        if (input == null || input.connectionId() == null || input.connectionId().isBlank())
            throw new IllegalArgumentException("请选择消息连接");
        if (input.pushTime() == null || !input.pushTime().matches("(?:[01]\\d|2[0-3]):[0-5]\\d"))
            throw new IllegalArgumentException("播报时间须为 HH:mm");
        try { LocalTime.parse(input.pushTime()); ZoneId.of(input.timeZone()); }
        catch (DateTimeParseException | java.time.zone.ZoneRulesException | NullPointerException exception) {
            throw new IllegalArgumentException("请选择有效的播报时间和 IANA 时区", exception);
        }
        if (!Double.isFinite(input.timeoutDays()) || input.timeoutDays() < 0.01 || input.timeoutDays() > 365)
            throw new IllegalArgumentException("潜水阈值须为 0.01～365 天");
        if (input.retentionDays() < 7 || input.retentionDays() > 365 || input.retentionDays() < input.timeoutDays())
            throw new IllegalArgumentException("保留天数须为 7～365，且不小于潜水阈值");
        String template = input.alertTemplate() == null ? "" : input.alertTemplate().trim();
        if (template.isEmpty() || template.length() > 500) throw new IllegalArgumentException("播报模板须为 1～500 个字符");
        var matcher = PLACEHOLDER.matcher(template);
        while (matcher.find()) if (!List.of("nickname", "days", "last_seen").contains(matcher.group(1)))
            throw new IllegalArgumentException("模板仅支持 {nickname}、{days}、{last_seen}");
        if (input.whitelistUserIds().size() > 2000 || input.whitelistUserIds().stream().anyMatch(id -> id == null || id.isBlank()))
            throw new IllegalArgumentException("白名单最多 2000 人，成员不能为空");
        String channelId = input.channelId() == null ? "" : input.channelId().trim();
        ActivityPolicy policy = new ActivityPolicy(input.connectionId(), channelId, input.enabled(), input.whitelistMode(),
                input.whitelistUserIds().stream().distinct().toList(), input.pushTime(), input.timeZone(),
                input.timeoutDays(), input.retentionDays(), template);
        store.save(ActivityStore.POLICIES, ActivityStore.key(policy.connectionId(), channelId),
                new StoredPolicy(null, policy.connectionId(), channelId, policy));
        cache.clear();
        return policy;
    }

    public synchronized void inherit(String connectionId, String channelId) {
        if (channelId == null || channelId.isBlank()) throw new IllegalArgumentException("连接默认设置不能恢复继承");
        store.delete(ActivityStore.POLICIES, ActivityStore.key(connectionId, channelId));
        cache.clear();
    }

    public List<StoredPolicy> configured() { return store.all(ActivityStore.POLICIES, StoredPolicy.class); }

    public record StoredPolicy(String id, String connectionId, String channelId, ActivityPolicy policy) { }
}
