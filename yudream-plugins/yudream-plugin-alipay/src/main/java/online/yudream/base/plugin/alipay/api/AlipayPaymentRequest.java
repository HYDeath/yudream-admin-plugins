package online.yudream.base.plugin.alipay.api;

import java.math.BigDecimal;

public record AlipayPaymentRequest(String outTradeNo, BigDecimal amount, String subject, String body,
                                   String notifyUrl, String returnUrl) {
}
