package online.yudream.base.plugin.epay.application;

import java.util.List;

public record EpayMerchantSaveCmd(String name, boolean enabled, List<String> callbackOrigins, List<String> privateCallbackAddresses) {
    public EpayMerchantSaveCmd(String name, boolean enabled, List<String> callbackOrigins) {
        this(name, enabled, callbackOrigins, null);
    }
}
