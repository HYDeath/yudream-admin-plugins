package online.yudream.base.plugin.rewarddelivery.application;

import online.yudream.base.plugin.rewarddelivery.api.RewardDeliveryApi;
import online.yudream.base.plugin.rewarddelivery.infrastructure.RewardRepository;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.wallet.api.PluginWalletChangeRequest;
import online.yudream.base.plugin.wallet.api.PluginWalletService;
import online.yudream.base.plugin.wallet.api.PluginWalletTransaction;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 钱包插件代码是 yudream-wallet：奖励事件必须经它入账，而不是永远停在 PENDING。 */
class RewardServiceWalletTest {
    private final Map<String, Map<String, Object>> docs = new HashMap<>();
    private final List<PluginWalletChangeRequest> credits = new ArrayList<>();
    private final List<String> lookups = new ArrayList<>();

    private final PluginDocumentStore store = (PluginDocumentStore) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginDocumentStore.class}, (p, m, a) -> switch (m.getName()) {
                case "findById" -> Optional.ofNullable(docs.get((String) a[1]));
                case "save" -> {
                    @SuppressWarnings("unchecked") Map<String, Object> doc = (Map<String, Object>) a[2];
                    docs.put((String) a[1], doc);
                    yield null;
                }
                default -> throw new UnsupportedOperationException(m.getName());
            });

    private final PluginWalletService wallet = (PluginWalletService) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{PluginWalletService.class}, (p, m, a) -> {
                if (!m.getName().equals("credit")) throw new UnsupportedOperationException(m.getName());
                PluginWalletChangeRequest request = (PluginWalletChangeRequest) a[0];
                credits.add(request);
                return new PluginWalletTransaction("tx-" + credits.size(), request.businessNo(), "CREDIT", "reward",
                        request.assetCode(), null, request.userId(), request.amount(), null, request.amount(), request.remark(), 0L);
            });

    private PluginContext context(boolean walletInstalled) {
        return (PluginContext) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PluginContext.class},
                (p, m, a) -> {
                    if (!m.getName().equals("service")) throw new UnsupportedOperationException(m.getName());
                    lookups.add((String) a[0]);
                    return walletInstalled && "yudream-wallet".equals(a[0]) && a[1] == PluginWalletService.class
                            ? Optional.of(wallet) : Optional.empty();
                });
    }

    private static RewardDeliveryApi.RewardEvent event(String id) {
        return new RewardDeliveryApi.RewardEvent(id, "invitation", "123456789", "CNY", new BigDecimal("1.50"), "rule-1", Map.of());
    }

    @Test
    void creditsThroughInstalledWalletPlugin() {
        var service = new RewardService(context(true), new RewardRepository(store));
        var doc = service.submit(event("evt-1"));
        assertEquals("GRANTED", doc.get("status"));
        assertEquals("tx-1", doc.get("transactionId"));
        assertEquals(List.of("yudream-wallet"), lookups);
        assertEquals("reward:evt-1", credits.getFirst().businessNo());
        assertEquals(doc, service.submit(event("evt-1")), "same eventId stays idempotent");
        assertEquals(1, credits.size());
    }

    @Test
    void staysPendingWithoutWallet() {
        var doc = new RewardService(context(false), new RewardRepository(store)).submit(event("evt-2"));
        assertEquals("PENDING", doc.get("status"));
        assertEquals(0, credits.size());
    }
}
