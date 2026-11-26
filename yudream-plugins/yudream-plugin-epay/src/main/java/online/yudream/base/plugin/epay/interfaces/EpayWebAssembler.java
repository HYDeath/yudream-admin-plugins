package online.yudream.base.plugin.epay.interfaces;

import online.yudream.base.plugin.epay.application.EpayMerchantSaveCmd;
import online.yudream.base.plugin.epay.domain.EpayMerchant;
import online.yudream.base.plugin.epay.domain.EpayOrder;
import online.yudream.base.plugin.epay.interfaces.request.EpayMerchantRequest;

import java.util.LinkedHashMap;
import java.util.Map;

public final class EpayWebAssembler {
    public EpayMerchantSaveCmd command(EpayMerchantRequest request) {
        return new EpayMerchantSaveCmd(request.name(), request.enabled(), request.callbackOrigins(), request.privateCallbackAddresses());
    }

    public Map<String, Object> merchant(EpayMerchant value) {
        return Map.of("pid", value.pid(), "name", value.name(), "enabled", value.enabled(),
                "callbackOrigins", value.callbackOrigins(), "privateCallbackAddresses", value.privateCallbackAddresses(),
                "createdAt", value.createdAt(), "updatedAt", value.updatedAt());
    }

    public Map<String, Object> order(EpayOrder value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tradeNo", value.tradeNo()); result.put("pid", value.pid()); result.put("outTradeNo", value.outTradeNo());
        result.put("name", value.name()); result.put("money", value.money().toPlainString()); result.put("status", value.status());
        result.put("alipayTradeNo", value.alipayTradeNo()); result.put("createdAt", value.createdAt()); result.put("paidAt", value.paidAt());
        result.put("notifyAttempts", value.notifyAttempts()); result.put("nextNotifyAt", value.nextNotifyAt());
        result.put("notifiedAt", value.notifiedAt()); result.put("notifyError", value.notifyError());
        return result;
    }
}
