package online.yudream.base.plugin.epay.domain;

import java.math.BigDecimal;

public record EpayOrder(String tradeNo, String pid, String outTradeNo, String name, BigDecimal money,
                        String notifyUrl, String returnUrl, String param, String keyRef, String payToken,
                        String payPayload, String appId, String sellerId, String status, String alipayTradeNo,
                        long createdAt, long paidAt, int notifyAttempts, long nextNotifyAt, long notifiedAt,
                        String notifyError) {
    public EpayOrder ready(String payload, String app, String seller) {
        return new EpayOrder(tradeNo, pid, outTradeNo, name, money, notifyUrl, returnUrl, param, keyRef, payToken,
                payload, app, seller, "PAYING", alipayTradeNo, createdAt, paidAt, notifyAttempts, nextNotifyAt, notifiedAt, notifyError);
    }

    public EpayOrder paid(String alipayTradeNo, long now) {
        return new EpayOrder(tradeNo, pid, outTradeNo, name, money, notifyUrl, returnUrl, param, keyRef, payToken,
                payPayload, appId, sellerId, "PAID", alipayTradeNo, createdAt, now, 0, now, 0, null);
    }

    public EpayOrder notification(int attempts, long next, long delivered, String error) {
        return new EpayOrder(tradeNo, pid, outTradeNo, name, money, notifyUrl, returnUrl, param, keyRef, payToken,
                payPayload, appId, sellerId, status, alipayTradeNo, createdAt, paidAt, attempts, next, delivered, error);
    }

    public boolean paid() { return "PAID".equals(status); }
}
