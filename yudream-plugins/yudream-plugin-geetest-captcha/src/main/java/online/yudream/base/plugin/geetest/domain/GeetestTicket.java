package online.yudream.base.plugin.geetest.domain;

import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

/**
 * 一次人机验证产生的票据。
 *
 * <p>票据按「注册主体」绑定：宿主的 {@code RegisterAttempt} 只提供
 * username/nickname/email（attributes 恒为空 Map），拦截器无法携带票据本身，
 * 因此只能按账号反查——{@link #subjectKey} 即由 username+email 归一化后摘要得到，
 * 作为文档 id，保证同一主体只有一个未消费票据。</p>
 *
 * <p>{@code consumed} 用整数而非布尔：宿主 {@code updateIfFieldAtMost} 依赖
 * 数值比较做 CAS（FindAndModify + lte），0 → 1 即「消费成功」。</p>
 */
public record GeetestTicket(
        String id,
        String subjectKey,
        String mode,
        String clientIp,
        String userAgent,
        long issuedAtMillis,
        long expiresAtMillis,
        int consumed,
        String provenance
) {

    public static final String MODE_ONLINE = "online";
    public static final String MODE_OFFLINE = "offline";
    /** 极验服务不可达时按官方建议放行的降级票据，单独标记以便审计追溯。 */
    public static final String MODE_DEGRADED = "degraded";

    public boolean expired(long nowMillis) {
        return nowMillis >= expiresAtMillis;
    }

    public boolean consumedValue() {
        return consumed > 0;
    }

    /**
     * 主体键：username + email 归一化（trim + 小写）后取 SHA-256。
     * 不做明文拼接，避免把邮箱写进文档 id 与日志。
     */
    public static String subjectKey(String username, String email) {
        String normalizedUsername = username == null ? "" : username.trim().toLowerCase();
        String normalizedEmail = email == null ? "" : email.trim().toLowerCase();
        return sha256Hex(normalizedUsername + "\u0000" + normalizedEmail);
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
