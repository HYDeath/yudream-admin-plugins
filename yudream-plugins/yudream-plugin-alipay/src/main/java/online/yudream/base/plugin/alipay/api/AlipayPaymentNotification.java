package online.yudream.base.plugin.alipay.api;

import java.math.BigDecimal;

public record AlipayPaymentNotification(String outTradeNo, String tradeNo, BigDecimal amount, String tradeStatus) {
    public boolean paid() {
        return "TRADE_SUCCESS".equals(tradeStatus) || "TRADE_FINISHED".equals(tradeStatus);
    }
}
