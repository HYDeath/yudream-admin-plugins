package online.yudream.base.plugin.alipay.application.service;

import online.yudream.base.plugin.alipay.api.AlipayPaymentRequest;
import online.yudream.base.plugin.alipay.application.cmd.AlipayRechargeCreateCmd;
import online.yudream.base.plugin.alipay.domain.aggregate.AlipayRechargeOrder;
import online.yudream.base.plugin.alipay.domain.enumerate.AlipayProductType;
import online.yudream.base.plugin.alipay.domain.valobj.AlipayConfig;
import online.yudream.base.plugin.alipay.infrastructure.repository.AlipayRepository;
import online.yudream.base.plugin.alipay.infrastructure.service.AlipayGatewayService;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.wallet.api.PluginWalletService;
import online.yudream.base.plugin.wallet.api.PluginWalletTransaction;
import online.yudream.base.plugin.wallet.api.payment.PluginPaymentCreateResult;
import online.yudream.base.plugin.wallet.api.payment.PluginWalletRechargeRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AlipayRechargeSafetyTest {
    private AlipayRepository repository;
    private AlipayGatewayService gateway;
    private PluginWalletService wallet;
    private AlipayAppService service;
    private final AtomicReference<AlipayRechargeOrder> saved = new AtomicReference<>();
    private AlipayConfig config;

    @BeforeEach
    void setup() {
        repository = mock(AlipayRepository.class);
        gateway = mock(AlipayGatewayService.class);
        wallet = mock(PluginWalletService.class);
        config = new AlipayConfig("app-one", "2088000000000001", "private", "public", "https://openapi.alipay.com/gateway.do", null, null, "RSA2", "UTF-8", true);
        when(repository.config()).thenAnswer(call -> config);
        when(gateway.verifyNotify(any(), anyMap())).thenReturn(true);
        when(repository.findOrder(anyString())).thenAnswer(call -> Optional.ofNullable(saved.get()).filter(o -> o.outTradeNo().equals(call.getArgument(0))));
        when(repository.saveOrder(any())).thenAnswer(call -> { saved.set(call.getArgument(0)); return call.getArgument(0); });
        when(wallet.credit(any())).thenReturn(new PluginWalletTransaction("tx-1", "business", "CREDIT", "ALIPAY", "CNY", null, "1", BigDecimal.TEN, null, BigDecimal.TEN, null, 1));
        service = new AlipayAppService(repository, gateway, wallet, mock(FrameworkServices.class));
        saved.set(AlipayRechargeOrder.create("1", "CNY", BigDecimal.TEN, new BigDecimal("30"), "充值", null, AlipayProductType.PAGE)
                .withIdentity(config.appId(), config.sellerId()).withOrderString("form"));
    }

    private Map<String, String> notification() {
        return new LinkedHashMap<>(Map.of("out_trade_no", saved.get().outTradeNo(), "trade_no", "alipay-trade-1", "trade_status", "TRADE_SUCCESS",
                "total_amount", "10.00", "app_id", "app-one", "seller_id", "2088000000000001", "sign_type", "RSA2", "sign", "signature"));
    }

    @Test
    void rejectsInvalidSignatureAppSellerAmountAndMissingTradeNumber() {
        for (Map.Entry<String, String> invalid : Map.of("app_id", "other-app", "seller_id", "2088000000000099", "total_amount", "0.01", "trade_no", "").entrySet()) {
            var params = notification(); params.put(invalid.getKey(), invalid.getValue());
            assertThrows(IllegalArgumentException.class, () -> service.handleNotify(params));
        }
        when(gateway.verifyNotify(any(), anyMap())).thenReturn(false);
        assertThrows(IllegalArgumentException.class, () -> service.handleNotify(notification()));
        verifyNoInteractions(wallet);
    }

    @Test
    void ignoresNonSuccessStatusesAndCreditsServerAmountOnlyOnce() {
        var waiting = notification(); waiting.put("trade_status", "WAIT_BUYER_PAY");
        assertTrue(service.handleNotify(waiting).success());
        verifyNoInteractions(wallet);
        assertTrue(service.handleNotify(notification()).success());
        assertTrue(service.handleNotify(notification()).success());
        verify(wallet, times(1)).credit(argThat(request -> request.amount().compareTo(new BigDecimal("30")) == 0
                && request.businessNo().equals("alipay:" + saved.get().outTradeNo())));
        var changedTrade = notification(); changedTrade.put("trade_no", "different-trade");
        assertThrows(IllegalArgumentException.class, () -> service.handleNotify(changedTrade));
        var changedAmount = notification(); changedAmount.put("total_amount", "1.00");
        assertThrows(IllegalArgumentException.class, () -> service.handleNotify(changedAmount));
    }

    @Test
    void retriesAfterOrderPersistenceFailureUseSameWalletBusinessNumber() {
        doThrow(new IllegalStateException("temporary"))
                .doAnswer(call -> { saved.set(call.getArgument(0)); return call.getArgument(0); }).when(repository).saveOrder(any());
        assertThrows(IllegalStateException.class, () -> service.handleNotify(notification()));
        assertTrue(service.handleNotify(notification()).success());
        verify(wallet, times(2)).credit(argThat(request -> request.businessNo().equals("alipay:" + saved.get().outTradeNo())));
    }

    @Test
    void disablingNewPaymentsDoesNotDropExistingNotifications() {
        config = new AlipayConfig(config.appId(), config.sellerId(), config.privateKey(), config.alipayPublicKey(), config.gatewayUrl(), null, null, "RSA2", "UTF-8", false);
        assertTrue(service.handleNotify(notification()).success());
        assertThrows(IllegalArgumentException.class, () -> service.createPayment(new AlipayPaymentRequest("EP-test", BigDecimal.TEN, "test", null, "https://site.example/notify", "https://site.example/return")));
    }

    @Test
    void userCannotSupplyOwnerOrCreditAmountOrSkipWalletRules() {
        var order = saved.get();
        when(wallet.createRecharge(any())).thenReturn(new PluginPaymentCreateResult("alipay", "支付宝", order.outTradeNo(), "CNY", BigDecimal.TEN,
                new BigDecimal("30"), "PAGE", "PAYING", "HTML_FORM", "trusted-form", 1));
        var dto = service.createRecharge(new AlipayRechargeCreateCmd("victim", "CNY", BigDecimal.TEN, new BigDecimal("999999"), "test", null, "PAGE"), 42L);
        assertEquals("trusted-form", dto.payPayload());
        ArgumentCaptor<PluginWalletRechargeRequest> request = ArgumentCaptor.forClass(PluginWalletRechargeRequest.class);
        verify(wallet).createRecharge(request.capture());
        assertEquals("42", request.getValue().userId());
        assertEquals(BigDecimal.TEN, request.getValue().payAmount());
        verify(gateway, never()).createPayPayload(any(), any());
    }

    @Test
    void externalCollectionUsesConfiguredAlipayWithoutWalletCredit() {
        when(gateway.createPagePayForm(any(), anyString(), any(), anyString(), isNull())).thenReturn("official-form");
        var result = service.createPayment(new AlipayPaymentRequest("EP-test", BigDecimal.TEN, "external", null, "https://site.example/notify", "https://site.example/return"));
        assertEquals("official-form", result.payPayload());
        assertEquals(config.sellerId(), result.sellerId());
        verifyNoInteractions(wallet);
        verify(repository, never()).saveOrder(any());
    }
}
