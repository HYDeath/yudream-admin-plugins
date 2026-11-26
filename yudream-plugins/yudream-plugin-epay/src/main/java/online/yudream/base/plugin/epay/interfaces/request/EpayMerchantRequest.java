package online.yudream.base.plugin.epay.interfaces.request;

import java.util.List;

public record EpayMerchantRequest(String name, boolean enabled, List<String> callbackOrigins, List<String> privateCallbackAddresses) { }
