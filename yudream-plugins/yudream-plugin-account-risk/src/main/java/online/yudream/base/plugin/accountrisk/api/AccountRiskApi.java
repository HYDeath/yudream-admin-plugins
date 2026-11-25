package online.yudream.base.plugin.accountrisk.api;

import java.util.List;
import java.util.Map;

public interface AccountRiskApi {
    record Decision(String userId, String status, int score, List<String> signals, long assessedAt) {}

    Decision assess(String userId, Map<String, Object> context);

    Decision decision(String userId);

    void mark(String userId, String status, String reason, String reviewer);
}
