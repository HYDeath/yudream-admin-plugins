package online.yudream.base.plugin.rewarddelivery.api;

import java.math.BigDecimal;
import java.util.Map;

public interface RewardDeliveryApi {
    record RewardEvent(String eventId, String source, String userId, String assetCode, BigDecimal amount, String ruleId, Map<String,Object> payload) {}
    Map<String,Object> submit(RewardEvent event);
}
