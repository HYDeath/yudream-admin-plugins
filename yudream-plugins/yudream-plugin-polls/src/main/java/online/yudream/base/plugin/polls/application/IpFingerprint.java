package online.yudream.base.plugin.polls.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** IP 指纹：只存哈希，避免把明文 IP 落到插件文档里。 */
final class IpFingerprint {
    private IpFingerprint() {
    }

    static String hash(String ip) {
        if (ip == null || ip.isBlank()) {
            return "";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(ip.trim().getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                builder.append(String.format("%02x", bytes[i]));
            }
            return builder.toString();
        }
        catch (java.security.NoSuchAlgorithmException e) {
            return Integer.toHexString(ip.trim().hashCode());
        }
    }
}
