package online.yudream.base.plugin.bilibilitriple.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import online.yudream.base.plugin.bilibilitriple.infrastructure.JsonSupport;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/** Validated, immutable configuration snapshots; all query endpoints exclude secrets. */
public final class SettingsService {
    private static final String COLLECTION = "settings";
    private final PluginDocumentStore documents;
    private final JsonSupport json;
    private volatile Map<String, Object> values;

    public SettingsService(PluginContext context, JsonSupport json) {
        this(context.documents(), json);
    }
    public SettingsService(PluginDocumentStore documents, JsonSupport json) {
        this.documents = documents;
        this.json = json;
        this.values = defaults();
        Map<String, Object> saved = documents.findById(COLLECTION, "global").orElse(Map.of());
        Map<String, Object> initial = new LinkedHashMap<>(values);
        for (var entry : saved.entrySet()) if (initial.containsKey(entry.getKey())) initial.put(entry.getKey(), normalize(entry.getKey(), entry.getValue()));
        values = Map.copyOf(initial);
    }
    private static Map<String, Object> defaults() {
        return Map.ofEntries(Map.entry("enabled", true), Map.entry("commentEnabled", false), Map.entry("bvids", List.of()),
                Map.entry("coinsRequired", 1), Map.entry("clickCooldownSeconds", 10),
                Map.entry("windowMax", 3), Map.entry("pollIntervalSeconds", 3),
                Map.entry("upstreamGapMillis", 1200), Map.entry("riskBaseSeconds", 1800),
                Map.entry("riskMaxSeconds", 21600), Map.entry("sessionMinutes", 30),
                Map.entry("proofMinutes", 5), Map.entry("autoCheckEnabled", true),
                Map.entry("autoCheckHours", 4), Map.entry("autoCheckGapSeconds", 5));
    }
    public boolean enabled() { return (boolean) values.get("enabled"); }
    public boolean autoCheck() { return enabled() && !bvids().isEmpty() && (boolean) values.get("autoCheckEnabled"); }
    public int coinsRequired() { return number("coinsRequired"); }
    public int cooldownSeconds() { return number("clickCooldownSeconds"); }
    public int windowMax() { return number("windowMax"); }
    public int number(String key) { return ((Number) values.get(key)).intValue(); }
    @SuppressWarnings("unchecked") public List<String> bvids() { return (List<String>) values.get("bvids"); }
    public String policyKey() { return String.join(",", bvids()) + ":" + coinsRequired(); }
    public Map<String, Object> effective() { return values; }
    public synchronized Map<String, Object> update(Map<String, Object> patch) {
        if (patch == null || patch.isEmpty()) throw new IllegalArgumentException("没有要保存的配置");
        Map<String, Object> next = new LinkedHashMap<>(values);
        patch.forEach((key, value) -> next.put(key, normalize(key, value)));
        if ((int) next.get("riskBaseSeconds") > (int) next.get("riskMaxSeconds")) throw new IllegalArgumentException("初始冷却不能超过最大冷却");
        documents.save(COLLECTION, "global", next);
        values = Map.copyOf(next);
        return values;
    }
    public static boolean validBvid(String value) { return value != null && value.matches("BV1[0-9A-Za-z]{9}"); }
    private Object normalize(String key, Object value) {
        if (List.of("enabled", "commentEnabled", "autoCheckEnabled").contains(key)) {
            if (!(value instanceof Boolean)) throw new IllegalArgumentException("功能开关必须为布尔值");
            return value;
        }
        if (key.equals("bvids")) {
            if (!(value instanceof List<?> list) || list.size() > 3) throw new IllegalArgumentException("请填写最多三个 BVID");
            List<String> ids = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof String text) || !validBvid(text.trim())) throw new IllegalArgumentException("BVID 格式不正确");
                if (!ids.contains(text.trim())) ids.add(text.trim());
            }
            return List.copyOf(ids);
        }
        int max = switch (key) {
            case "coinsRequired" -> 2;
            case "clickCooldownSeconds" -> 3600;
            case "windowMax" -> 30;
            case "pollIntervalSeconds" -> 30;
            case "upstreamGapMillis" -> 10000;
            case "riskBaseSeconds", "riskMaxSeconds" -> 86400;
            case "sessionMinutes" -> 60;
            case "proofMinutes" -> 10;
            case "autoCheckHours" -> 168;
            case "autoCheckGapSeconds" -> 60;
            default -> throw new IllegalArgumentException("未知配置项：" + key);
        };
        int min = switch (key) { case "pollIntervalSeconds", "autoCheckGapSeconds" -> 2; case "upstreamGapMillis" -> 300; case "riskBaseSeconds", "riskMaxSeconds" -> 60; default -> 1; };
        if (!(value instanceof Number n) || n.doubleValue() != n.intValue() || n.intValue() < min || n.intValue() > max) throw new IllegalArgumentException("配置项 " + key + " 必须在 " + min + "~" + max + " 之间");
        return n.intValue();
    }
    /** Plain Map so the host wraps it as {code:200,data}; the admin client rejects unwrapped bodies. */
    public Map<String, Object> schema() {
        try (var in = getClass().getResourceAsStream("/settings-schema.json")) {
            if (in == null) throw new IllegalStateException("缺少设置定义");
            return new ObjectMapper().readValue(in, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { });
        } catch (java.io.IOException e) { throw new IllegalStateException("无法读取设置定义", e); }
    }
}
