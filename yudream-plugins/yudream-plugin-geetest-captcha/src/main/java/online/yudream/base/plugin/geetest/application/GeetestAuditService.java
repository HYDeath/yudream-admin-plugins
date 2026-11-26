package online.yudream.base.plugin.geetest.application;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 失败审计。
 *
 * <p>落库字段只允许：来源 IP、时间、原因、模式、票据摘要（SHA-256 前 12 位）。
 * <b>绝不落完整票据、绝不落密钥</b>——票据是可用凭证，完整留存等于给拖库者直接发通行证。</p>
 */
public class GeetestAuditService {

    public static final String COLLECTION = "geetest_audit";

    private final PluginDocumentStore documents;

    public GeetestAuditService(PluginDocumentStore documents) {
        this.documents = documents;
    }

    public void recordFailure(String clientIp, String reason, String mode, String ticket) {
        record("failure", clientIp, reason, mode, ticket);
    }

    public void recordDegraded(String clientIp, String reason, String mode) {
        record("degraded", clientIp, reason, mode, null);
    }

    public void recordSuccess(String clientIp, String mode, String ticket) {
        record("success", clientIp, "", mode, ticket);
    }

    private void record(String outcome, String clientIp, String reason, String mode, String ticket) {
        long now = System.currentTimeMillis();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("outcome", outcome);
        doc.put("clientIp", clientIp == null ? "" : clientIp.trim());
        doc.put("reason", clamp(reason, 200));
        doc.put("mode", mode == null ? "" : mode);
        doc.put("ticketDigest", ticket == null ? "" : GeetestSigner.ticketDigest(ticket));
        doc.put("atMillis", now);
        // id 用时间戳 + 摘要，天然按时间有序且不暴露票据
        documents.save(COLLECTION, now + "-" + Long.toHexString(Double.doubleToLongBits(Math.random())), doc);
    }

    private static String clamp(String value, int max) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }
}
