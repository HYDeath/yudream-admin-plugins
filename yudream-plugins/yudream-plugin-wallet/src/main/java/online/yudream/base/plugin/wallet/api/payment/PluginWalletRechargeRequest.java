package online.yudream.base.plugin.wallet.api.payment;

import java.math.BigDecimal;

/** Wallet recharge input. The wallet alone calculates the credited amount. */
public record PluginWalletRechargeRequest(String userId, String channelCode, String assetCode,
                                         BigDecimal payAmount, String productType, String remark) {
}
