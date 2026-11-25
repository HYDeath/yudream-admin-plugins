package online.yudream.base.plugin.accountrisk.application;

import online.yudream.base.plugin.accountrisk.api.AccountRiskApi;
import online.yudream.base.plugin.accountrisk.infrastructure.RiskRepository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class RiskService implements AccountRiskApi {
    private final RiskRepository repository;

    public RiskService(RiskRepository repository) {
        this.repository = repository;
    }

    @Override
    public synchronized Decision assess(String userId, Map<String, Object> context) {
        String owner = required(userId);
        Map<String, Object> current = repository.find(owner).orElse(Map.of());
        List<String> signals = new ArrayList<>();
        int score = 0;
        for (Map.Entry<String, Object> entry : context == null ? Map.<String, Object>of().entrySet() : context.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (value == null || String.valueOf(value).isBlank()) continue;
            switch (key) {
                case "sharedQq", "sharedBilibili", "sharedOfficialUuid", "sharedOfflineUuid", "sharedIp" -> {
                    boolean shared = value instanceof Boolean b ? b : Boolean.parseBoolean(String.valueOf(value));
                    if (shared) { score += 25; signals.add(key); }
                }
                case "newAccount", "recentRegistration" -> {
                    boolean recent = value instanceof Boolean b ? b : Boolean.parseBoolean(String.valueOf(value));
                    if (recent) { score += 10; signals.add(key); }
                }
                case "manualScore" -> {
                    try { score += Math.max(0, Math.min(100, Integer.parseInt(String.valueOf(value)))); }
                    catch (NumberFormatException ignored) { }
                }
                default -> { }
            }
        }
        score = Math.min(100, score);
        String existingStatus = String.valueOf(current.getOrDefault("status", "CLEAR"));
        String status = "BLOCKED".equals(existingStatus) || "REVIEW".equals(existingStatus)
                ? existingStatus : score >= 30 ? "REVIEW" : "CLEAR";
        long now = System.currentTimeMillis();
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("userId", owner);
        document.put("status", status);
        document.put("score", score);
        document.put("signals", signals);
        document.put("assessedAt", now);
        document.put("reviewer", current.getOrDefault("reviewer", ""));
        document.put("reason", current.getOrDefault("reason", ""));
        repository.save(owner, document);
        return new Decision(owner, status, score, List.copyOf(signals), now);
    }

    @Override
    public synchronized Decision decision(String userId) {
        String owner = required(userId);
        Map<String, Object> document = repository.find(owner).orElse(Map.of(
                "userId", owner, "status", "CLEAR", "score", 0, "signals", List.of(), "assessedAt", 0L));
        return toDecision(document);
    }

    @Override
    public synchronized void mark(String userId, String status, String reason, String reviewer) {
        String owner = required(userId);
        String normalized = status == null ? "" : status.trim().toUpperCase();
        if (!List.of("CLEAR", "REVIEW", "BLOCKED").contains(normalized)) throw new IllegalArgumentException("风险状态无效");
        Map<String, Object> current = new LinkedHashMap<>(repository.find(owner).orElse(Map.of()));
        current.put("userId", owner);
        current.put("status", normalized);
        current.put("reason", clean(reason, 500));
        current.put("reviewer", clean(reviewer, 120));
        current.put("reviewedAt", System.currentTimeMillis());
        repository.save(owner, current);
    }

    private static Decision toDecision(Map<String, Object> document) {
        List<String> signals = document.get("signals") instanceof List<?> list
                ? list.stream().map(String::valueOf).toList() : List.of();
        return new Decision(String.valueOf(document.get("userId")), String.valueOf(document.getOrDefault("status", "CLEAR")),
                number(document.get("score")), signals, number(document.get("assessedAt")));
    }

    private static String required(String userId) {
        String value = userId == null ? "" : userId.trim();
        if (!value.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException("userId 无效");
        return value;
    }

    private static String clean(String value, int max) {
        String result = value == null ? "" : value.trim();
        return result.length() > max ? result.substring(0, max) : result;
    }

    private static int number(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }
}
