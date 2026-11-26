package online.yudream.base.plugin.alipay.interfaces.request;

import java.math.BigDecimal;

public record AlipayRechargeCreateRequest(
        String assetCode,
        BigDecimal amount,
        String body,
        String productType
) {
}
