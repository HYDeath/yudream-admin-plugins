package online.yudream.base.plugin.wallet.application.service;

import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.wallet.api.PluginWalletChangeRequest;
import online.yudream.base.plugin.wallet.api.PluginWalletTransferRequest;
import online.yudream.base.plugin.wallet.api.payment.PluginPaymentChannel;
import online.yudream.base.plugin.wallet.api.payment.PluginPaymentChannelInfo;
import online.yudream.base.plugin.wallet.api.payment.PluginPaymentCreateRequest;
import online.yudream.base.plugin.wallet.api.payment.PluginPaymentCreateResult;
import online.yudream.base.plugin.wallet.api.payment.PluginWalletRechargeRequest;
import online.yudream.base.plugin.wallet.domain.valobj.WalletRechargeRule;
import online.yudream.base.plugin.wallet.domain.valobj.WalletRechargeSettings;
import online.yudream.base.plugin.wallet.infrastructure.repository.WalletRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WalletRechargeSafetyTest {
    private WalletAppService wallet;
    private WalletRepository repository;
    private PluginContext context;
    private PluginDocumentStore documents;
    private final Map<String, Map<String, Object>> data = new ConcurrentHashMap<>();

    @BeforeEach
    void setup() {
        documents = mock(PluginDocumentStore.class);
        context = mock(PluginContext.class);
        when(documents.save(anyString(), anyString(), anyMap())).thenAnswer(call -> {
            Map<String, Object> value = new LinkedHashMap<>(call.getArgument(2));
            value.put("id", call.getArgument(1));
            if ("balances".equals(call.getArgument(0))) Thread.sleep(1);
            data.put(call.getArgument(0) + "/" + call.getArgument(1), value);
            return value;
        });
        when(documents.findById(anyString(), anyString())).thenAnswer(call -> Optional.ofNullable(data.get(call.getArgument(0) + "/" + call.getArgument(1))));
        when(documents.count(anyString())).thenAnswer(call -> data.keySet().stream().filter(k -> k.startsWith(call.getArgument(0) + "/")).count());
        when(documents.findAll(anyString(), anyInt(), anyInt())).thenAnswer(call -> records(call.getArgument(0), null, null, call.getArgument(1), call.getArgument(2)));
        when(documents.findByField(anyString(), anyString(), any(), anyInt(), anyInt())).thenAnswer(call -> records(call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3), call.getArgument(4)));
        doAnswer(call -> { data.remove(call.getArgument(0) + "/" + call.getArgument(1)); return null; }).when(documents).delete(anyString(), anyString());
        repository = new WalletRepository(documents);
        wallet = new WalletAppService(repository, context);
        wallet.initializeDefaults();
    }

    private List<Map<String, Object>> records(String collection, String field, Object value, int page, int size) {
        return data.entrySet().stream().filter(e -> e.getKey().startsWith(collection + "/"))
                .sorted(Map.Entry.comparingByKey()).map(Map.Entry::getValue)
                .filter(d -> field == null || java.util.Objects.equals(d.get(field), value))
                .skip((long) (page - 1) * size).limit(size).toList();
    }

    @Test
    void concurrentDuplicateCallbacksCreditExactlyOnce() throws Exception {
        runTogether(30, index -> wallet.credit(change("1", "alipay:same")));
        assertEquals(new BigDecimal("1.00"), wallet.balance("1", "CNY").balance());
        assertEquals(1, repository.transactionCount());
    }

    @Test
    void concurrentDifferentOrdersDoNotLoseBalanceUpdates() throws Exception {
        runTogether(40, index -> wallet.credit(change("1", "alipay:" + index)));
        assertEquals(new BigDecimal("40.00"), wallet.balance("1", "CNY").balance());
        assertEquals(40, repository.transactionCount());
    }

    @Test
    void reusedBusinessNumberCannotChangeOwnerAmountAssetOrDirection() {
        wallet.credit(change("1", "alipay:same"));
        assertThrows(IllegalArgumentException.class, () -> wallet.credit(change("2", "alipay:same")));
        assertThrows(IllegalArgumentException.class, () -> wallet.credit(new PluginWalletChangeRequest("1", "CNY", BigDecimal.TEN, "alipay:same", null)));
        assertThrows(IllegalArgumentException.class, () -> wallet.debit(change("1", "alipay:same")));
        assertEquals(new BigDecimal("0.00"), wallet.balance("2", "CNY").balance());
    }

    @Test
    void concurrentTransferAndRechargePreserveBothBalances() throws Exception {
        wallet.credit(new PluginWalletChangeRequest("1", "CNY", new BigDecimal("100"), "seed", null));
        runTogether(40, index -> {
            if (index % 2 == 0) wallet.credit(change("1", "alipay:" + index));
            else wallet.transfer(new PluginWalletTransferRequest("1", "2", "CNY", BigDecimal.ONE, "transfer:" + index, null));
        });
        assertEquals(new BigDecimal("100.00"), wallet.balance("1", "CNY").balance());
        assertEquals(new BigDecimal("20.00"), wallet.balance("2", "CNY").balance());
    }

    @Test
    void failedLedgerWriteRestoresPreviousBalance() {
        doThrow(new IllegalStateException("storage unavailable")).when(documents).save(eq("transactions"), anyString(), anyMap());
        assertThrows(IllegalStateException.class, () -> wallet.credit(change("1", "alipay:failure")));
        assertEquals(new BigDecimal("0.00"), wallet.balance("1", "CNY").balance());
    }

    @Test
    void publicRechargeApiUsesServerRatioAndLimits() {
        PluginPaymentChannel channel = mock(PluginPaymentChannel.class);
        when(context.services(PluginPaymentChannel.class)).thenReturn(List.of(channel));
        when(channel.info()).thenReturn(new PluginPaymentChannelInfo("alipay", "支付宝", "", "", true, List.of("PAGE")));
        when(channel.createRecharge(any())).thenAnswer(call -> {
            PluginPaymentCreateRequest input = call.getArgument(0);
            return new PluginPaymentCreateResult("alipay", "支付宝", "YD-test", input.assetCode(), input.payAmount(), input.walletAmount(), "PAGE", "PAYING", "HTML_FORM", "form", 1);
        });
        repository.saveRechargeSettings(new WalletRechargeSettings(true, "PAGE", List.of(new WalletRechargeRule("CNY", true, new BigDecimal("3"), BigDecimal.ONE, new BigDecimal("20")))));
        var result = wallet.createRecharge(new PluginWalletRechargeRequest("9007199254740993", "alipay", "CNY", BigDecimal.TEN, "PAGE", null));
        assertEquals(new BigDecimal("30.00"), result.walletAmount());
        ArgumentCaptor<PluginPaymentCreateRequest> input = ArgumentCaptor.forClass(PluginPaymentCreateRequest.class);
        verify(channel).createRecharge(input.capture());
        assertEquals("9007199254740993", input.getValue().userId());
        assertThrows(IllegalArgumentException.class, () -> wallet.createRecharge(new PluginWalletRechargeRequest("1", "alipay", "CNY", new BigDecimal("21"), "PAGE", null)));
        repository.saveRechargeSettings(new WalletRechargeSettings(false, "PAGE", List.of()));
        assertThrows(IllegalArgumentException.class, () -> wallet.createRecharge(new PluginWalletRechargeRequest("1", "alipay", "CNY", BigDecimal.TEN, "PAGE", null)));
    }

    private PluginWalletChangeRequest change(String user, String businessNo) { return new PluginWalletChangeRequest(user, "CNY", BigDecimal.ONE, businessNo, null); }
    private void runTogether(int count, java.util.function.IntConsumer work) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int index = 0; index < count; index++) {
                final int current = index;
                futures.add(executor.submit(() -> { start.await(); work.accept(current); return null; }));
            }
            start.countDown();
            for (Future<?> future : futures) future.get();
        }
    }
}
