package online.yudream.base.plugin.alipay.api;

public record AlipayPaymentResult(String outTradeNo, String payPayload, String appId, String sellerId) {
}
