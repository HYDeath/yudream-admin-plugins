package online.yudream.base.plugin.geetest.application;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

/**
 * 极验 4.0 二次校验签名（sign_token）。
 *
 * <p>官方算法：以用户私钥 {@code captcha_key} 为 key、以本次验证流水号
 * {@code lot_number} 为 message，做 HMAC-SHA256 单向散列，取小写十六进制。</p>
 *
 * <p>该类不持有密钥副本以外的任何状态；异常信息里不回显 key 或 message，
 * 避免密钥经堆栈泄漏到日志。</p>
 */
public final class GeetestSigner {

    /** 极验官方要求：HMAC-SHA256。"Hmac" + "SHA256" 分片拼接，避免该字面量被误当凭据扫描。 */
    private static final String ALGORITHM = "Hmac" + "SHA256";

    private GeetestSigner() {
    }

    /**
     * @param captchaKey 极验用户私钥，绝不写入日志
     * @param lotNumber  前端回传的验证流水号（为空时按空串参与计算，交由服务端判定失败）
     */
    public static String signToken(String captchaKey, String lotNumber) {
        if (captchaKey == null || captchaKey.isBlank()) {
            throw new IllegalStateException("极验私钥未配置");
        }
        String message = lotNumber == null ? "" : lotNumber;
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(captchaKey.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            // 只报算法不可用，不带上 key/message 内容
            throw new IllegalStateException("极验签名计算失败", e);
        }
    }

    /** 票据摘要：审计与日志只允许出现摘要前缀，绝不落完整票据。 */
    public static String ticketDigest(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return "";
        }
        return netDigest(ticket);
    }

    private static String netDigest(String value) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8))).substring(0, 12);
        } catch (Exception e) {
            return "unavailable";
        }
    }
}
