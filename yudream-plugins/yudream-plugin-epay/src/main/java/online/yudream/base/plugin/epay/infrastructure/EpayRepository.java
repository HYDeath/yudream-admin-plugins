package online.yudream.base.plugin.epay.infrastructure;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.epay.domain.EpayMerchant;
import online.yudream.base.plugin.epay.domain.EpayOrder;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class EpayRepository {
    private static final ObjectMapper JSON = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final PluginDocumentStore documents;

    public EpayRepository(PluginDocumentStore documents) { this.documents = documents; }
    public EpayMerchant save(EpayMerchant merchant) {
        documents.save("merchants", merchant.pid(), map(merchant));
        return merchant;
    }
    public EpayOrder save(EpayOrder order) {
        Map<String, Object> document = map(order);
        document.put("money", order.money().toPlainString());
        documents.save("orders", order.tradeNo(), document);
        return order;
    }
    public Optional<EpayMerchant> merchant(String pid) {
        return documents.findById("merchants", pid).map(d -> JSON.convertValue(d, EpayMerchant.class));
    }
    public Optional<EpayOrder> order(String tradeNo) {
        return documents.findById("orders", tradeNo).map(d -> JSON.convertValue(d, EpayOrder.class));
    }
    public List<EpayMerchant> merchants(int page, int size, String keyword) {
        if (keyword != null && !keyword.isBlank()) return matchingMerchants(keyword).stream().skip((long) (page - 1) * size).limit(size).toList();
        return documents.findAll("merchants", page, size).stream().map(d -> JSON.convertValue(d, EpayMerchant.class)).toList();
    }
    public long merchantCount(String keyword) { return keyword == null || keyword.isBlank() ? documents.count("merchants") : matchingMerchants(keyword).size(); }
    private List<EpayMerchant> matchingMerchants(String keyword) {
        String query = keyword.trim().toLowerCase(java.util.Locale.ROOT);
        List<EpayMerchant> matches = new java.util.ArrayList<>();
        for (int page = 1; ; page++) {
            List<Map<String, Object>> batch = documents.findAll("merchants", page, 200);
            batch.stream().map(d -> JSON.convertValue(d, EpayMerchant.class))
                    .filter(m -> m.pid().contains(query) || m.name().toLowerCase(java.util.Locale.ROOT).contains(query)).forEach(matches::add);
            if (batch.size() < 200) return matches;
        }
    }
    public List<EpayOrder> orders(String pid, int page, int size) {
        return (pid == null ? documents.findAll("orders", page, size) : documents.findByField("orders", "pid", pid, page, size))
                .stream().map(d -> JSON.convertValue(d, EpayOrder.class)).toList();
    }
    public long orderCount(String pid) {
        if (pid == null) return documents.count("orders");
        long count = 0;
        for (int page = 1; ; page++) {
            int batch = documents.findByField("orders", "pid", pid, page, 200).size();
            count += batch;
            if (batch < 200) return count;
        }
    }
    public List<EpayOrder> paidOrders(int page, int size) {
        return documents.findByField("orders", "status", "PAID", page, size).stream().map(d -> JSON.convertValue(d, EpayOrder.class)).toList();
    }
    private Map<String, Object> map(Object value) {
        return JSON.convertValue(value, new TypeReference<Map<String, Object>>() { });
    }
}
