package online.yudream.base.plugin.alipay.api;

import java.util.Map;

/** Official Alipay collection, independent of wallet recharge settlement. */
public interface AlipayPaymentService {
    AlipayPaymentResult createPayment(AlipayPaymentRequest request);
    AlipayPaymentNotification verifyNotification(Map<String, String> parameters, String appId, String sellerId);
}
