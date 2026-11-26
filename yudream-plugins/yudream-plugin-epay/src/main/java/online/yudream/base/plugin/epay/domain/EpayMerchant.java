package online.yudream.base.plugin.epay.domain;

import java.util.List;

public record EpayMerchant(String pid, String name, boolean enabled, List<String> callbackOrigins,
                           String keyRef, long createdAt, long updatedAt, List<String> privateCallbackAddresses) {
    public EpayMerchant {
        callbackOrigins = List.copyOf(callbackOrigins);
        privateCallbackAddresses = CallbackPolicy.privateAddresses(privateCallbackAddresses);
    }
}
