package online.yudream.base.plugin.geetest.application;

import online.yudream.base.plugin.geetest.domain.GeetestTicket;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 票据仓储：签发 + 一次性消费。
 *
 * <p>文档 id 直接取 {@link GeetestTicket#subjectKey}，即「一个注册主体同时只有一个待消费票据」，
 * 拦截器按账号 O(1) 命中，不需要扫描。</p>
 *
 * <p><b>一次消费的并发保证</b>来自宿主 {@code updateIfFieldAtMost}：它是
 * MongoDB {@code findAndModify(query consumed<=0, set consumed=1)} 的封装，
 * 两个并发注册只有一个能改成功，另一个拿到 false 被拒绝。这里绝不先读后写。</p>
 */
public class GeetestTicketService {

    public static final String COLLECTION = "geetest_tickets";

    private final PluginDocumentStore documents;

    public GeetestTicketService(PluginDocumentStore documents) {
        this.documents = documents;
    }

    /**
     * 签发（或覆盖）某主体的待消费票据。
     *
     * @param mode       online / offline / degraded
     * @param provenance 来源说明（如 whitelist-ip），仅用于审计展示
     */
    public GeetestTicket issue(String subjectKey, String mode, String clientIp, String userAgent,
                               int ttlSeconds, String provenance) {
        long now = System.currentTimeMillis();
        GeetestTicket ticket = new GeetestTicket(
                subjectKey, subjectKey, mode, safe(clientIp), truncate(safe(userAgent), 180),
                now, now + ttlSeconds * 1000L, 0, provenance);
        documents.save(COLLECTION, subjectKey, toDocument(ticket));
        return ticket;
    }

    public Optional<GeetestTicket> find(String subjectKey) {
        return documents.findById(COLLECTION, subjectKey).map(GeetestTicketService::fromDocument);
    }

    /**
     * 消费票据。成功返回 true，且该票据此后不可再被消费。
     *
     * <p>过期票据顺手删除，避免文档堆积。</p>
     */
    public ConsumeResult consume(String subjectKey) {
        Optional<GeetestTicket> found = find(subjectKey);
        if (found.isEmpty()) {
            return new ConsumeResult(false, "missing", null);
        }
        GeetestTicket ticket = found.get();
        long now = System.currentTimeMillis();
        if (ticket.consumedValue()) {
            return new ConsumeResult(false, "consumed", ticket);
        }
        if (ticket.expired(now)) {
            documents.delete(COLLECTION, subjectKey);
            return new ConsumeResult(false, "expired", ticket);
        }
        Map<String, Object> consumedDoc = toDocument(ticket);
        consumedDoc.put("consumed", 1);
        consumedDoc.put("consumedAtMillis", now);
        boolean claimed = documents.updateIfFieldAtMost(COLLECTION, subjectKey, "consumed", 0, consumedDoc);
        return new ConsumeResult(claimed, claimed ? "ok" : "consumed", ticket);
    }

    /** 失败计数与审计不需要票据本身，只要一个可读的标记。 */
    public record ConsumeResult(boolean success, String reason, GeetestTicket ticket) {
    }

    private static Map<String, Object> toDocument(GeetestTicket ticket) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("subjectKey", ticket.subjectKey());
        doc.put("mode", ticket.mode());
        doc.put("clientIp", ticket.clientIp());
        doc.put("userAgent", ticket.userAgent());
        doc.put("issuedAtMillis", ticket.issuedAtMillis());
        doc.put("expiresAtMillis", ticket.expiresAtMillis());
        doc.put("consumed", ticket.consumed());
        doc.put("provenance", ticket.provenance());
        return doc;
    }

    private static GeetestTicket fromDocument(Map<String, Object> doc) {
        return new GeetestTicket(
                text(doc.get("id"), text(doc.get("subjectKey"), "")),
                text(doc.get("subjectKey"), ""),
                text(doc.get("mode"), GeetestTicket.MODE_ONLINE),
                text(doc.get("clientIp"), ""),
                text(doc.get("userAgent"), ""),
                number(doc.get("issuedAtMillis")),
                number(doc.get("expiresAtMillis")),
                (int) number(doc.get("consumed")),
                text(doc.get("provenance"), ""));
    }

    private static String text(Object value, String fallback) {
        return value == null ? fallback : String.valueOf(value);
    }

    private static long number(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return value == null ? 0L : Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
