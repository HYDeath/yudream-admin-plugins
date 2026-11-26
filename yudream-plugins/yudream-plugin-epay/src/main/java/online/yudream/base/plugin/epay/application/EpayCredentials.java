package online.yudream.base.plugin.epay.application;

import online.yudream.base.plugin.epay.domain.EpayMerchant;

/** Issued once to the authenticated administrator; never stored in document collections. */
public record EpayCredentials(EpayMerchant merchant, String key) { }
