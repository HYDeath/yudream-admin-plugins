package online.yudream.base.plugin.epay;

import online.yudream.base.plugin.alipay.api.AlipayPaymentNotification;
import online.yudream.base.plugin.alipay.api.AlipayPaymentRequest;
import online.yudream.base.plugin.alipay.api.AlipayPaymentResult;
import online.yudream.base.plugin.alipay.api.AlipayPaymentService;
import online.yudream.base.plugin.epay.application.EpayAppService;
import online.yudream.base.plugin.epay.application.EpayCallbackSender;
import online.yudream.base.plugin.epay.application.EpayCredentials;
import online.yudream.base.plugin.epay.application.EpayMerchantSaveCmd;
import online.yudream.base.plugin.epay.domain.CallbackPolicy;
import online.yudream.base.plugin.epay.domain.EpayOrder;
import online.yudream.base.plugin.epay.domain.EpaySignature;
import online.yudream.base.plugin.epay.infrastructure.EpayRepository;
import online.yudream.base.plugin.epay.infrastructure.PublicCallbackClient;
import online.yudream.base.plugin.epay.interfaces.EpayHttpFacade;
import online.yudream.base.plugin.epay.interfaces.EpayParameters;
import online.yudream.base.plugin.epay.interfaces.EpayWebAssembler;
import online.yudream.base.plugin.epay.interfaces.controller.EpayAdminController;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EpayGatewayTest {
    private final Map<String, Map<String, Object>> documentsData = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, byte[]> secretData = new java.util.concurrent.ConcurrentHashMap<>();
    private final AtomicLong now = new AtomicLong(1_800_000_000_000L);
    private PluginDocumentStore documents;
    private PluginSecretStore secrets;
    private FrameworkServices framework;
    private AlipayPaymentService alipay;
    private EpayCallbackSender callback;
    private EpayRepository repository;
    private EpayAppService service;
    private EpayCredentials merchant;

    @BeforeEach
    void setup() throws Exception {
        documents = mock(PluginDocumentStore.class);
        secrets = mock(PluginSecretStore.class);
        framework = mock(FrameworkServices.class);
        alipay = mock(AlipayPaymentService.class);
        callback = mock(EpayCallbackSender.class);
        when(documents.save(anyString(), anyString(), anyMap())).thenAnswer(call -> {
            Map<String, Object> value = new LinkedHashMap<>(call.getArgument(2)); value.put("id", call.getArgument(1));
            documentsData.put(call.getArgument(0) + "/" + call.getArgument(1), value); return value;
        });
        when(documents.findById(anyString(), anyString())).thenAnswer(call -> Optional.ofNullable(documentsData.get(call.getArgument(0) + "/" + call.getArgument(1))));
        when(documents.findAll(anyString(), anyInt(), anyInt())).thenAnswer(call -> records(call.getArgument(0), null, null, call.getArgument(1), call.getArgument(2)));
        when(documents.findByField(anyString(), anyString(), any(), anyInt(), anyInt())).thenAnswer(call -> records(call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3), call.getArgument(4)));
        when(documents.count(anyString())).thenAnswer(call -> documentsData.keySet().stream().filter(k -> k.startsWith(call.getArgument(0) + "/")).count());
        doAnswer(call -> { secretData.put(call.getArgument(0), call.getArgument(1)); return null; }).when(secrets).put(anyString(), any());
        when(secrets.get(anyString())).thenAnswer(call -> Optional.ofNullable(secretData.get(call.getArgument(0))));
        when(framework.setting("app.web-url")).thenReturn(Optional.of("https://gateway.example"));
        when(alipay.createPayment(any())).thenAnswer(call -> {
            AlipayPaymentRequest input = call.getArgument(0);
            return new AlipayPaymentResult(input.outTradeNo(), "<form>official</form>", "app", "seller");
        });
        when(alipay.verifyNotification(anyMap(), eq("app"), eq("seller"))).thenAnswer(call -> {
            Map<String, String> params = call.getArgument(0);
            if (!"valid".equals(params.get("sign"))) throw new IllegalArgumentException("bad signature");
            return new AlipayPaymentNotification(params.get("out_trade_no"), params.get("trade_no"), new BigDecimal(params.get("total_amount")), params.get("trade_status"));
        });
        repository = new EpayRepository(documents);
        service = newService();
        merchant = service.createMerchant(new EpayMerchantSaveCmd("外部平台", true, List.of("https://merchant.example")));
    }
    private EpayAppService newService() { return new EpayAppService(repository, secrets, () -> alipay, framework, callback, now::get); }
    private List<Map<String, Object>> records(String collection, String field, Object value, int page, int size) {
        return documentsData.entrySet().stream().filter(e -> e.getKey().startsWith(collection + "/")).sorted(Map.Entry.comparingByKey())
                .map(Map.Entry::getValue).filter(d -> field == null || Objects.equals(d.get(field), value)).skip((long) (page - 1) * size).limit(size).toList();
    }
    private Map<String, String> request(EpayCredentials credentials, String number) {
        var params = new LinkedHashMap<>(Map.of("pid", credentials.merchant().pid(), "type", "alipay", "out_trade_no", number,
                "name", "会员 & 服务", "money", "12.30", "notify_url", "https://merchant.example/notify?source=one",
                "return_url", "https://merchant.example/return", "param", "中文+payload=1&test"));
        return signed(params, credentials.key());
    }
    private Map<String, String> signed(Map<String, String> params, String key) {
        params.put("sign", EpaySignature.sign(params, key)); params.put("sign_type", "MD5"); return params;
    }
    private Map<String, String> notification(EpayOrder order) {
        return new LinkedHashMap<>(Map.of("out_trade_no", order.tradeNo(), "trade_no", "alipay-transaction", "total_amount", "12.30", "trade_status", "TRADE_SUCCESS", "sign", "valid"));
    }

    @Test
    void officialLegacyMd5CanonicalizationAndUnicodeRoundTrip() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", EpaySignature.sign(Map.of("sign", "ignored", "sign_type", "RSA", "empty", ""), "abc"));
        var parameters = request(merchant, "order-1");
        assertTrue(EpaySignature.verify(parameters, merchant.key()));
        var order = service.createPayment(parameters); service.handleAlipayNotify(notification(order));
        var callbackParameters = service.notificationParameters(repository.order(order.tradeNo()).orElseThrow());
        assertTrue(EpaySignature.verify(callbackParameters, merchant.key()));
        assertEquals("中文+payload=1&test", callbackParameters.get("param"));
    }

    @Test
    void rejectsTamperedSignatureDisabledMerchantUnsupportedTypeAndInvalidMoney() {
        var params = request(merchant, "tampered"); params.put("money", "0.01");
        assertThrows(IllegalArgumentException.class, () -> service.createPayment(params));
        for (String amount : List.of("0", "-1", "1.001", "1e3", "NaN", "100000000", " 12.30 ")) {
            var invalid = request(merchant, "invalid-" + amount); invalid.put("money", amount); signed(invalid, merchant.key());
            assertThrows(IllegalArgumentException.class, () -> service.createPayment(invalid));
        }
        var unsupported = request(merchant, "wx"); unsupported.put("type", "wxpay"); signed(unsupported, merchant.key());
        assertThrows(IllegalArgumentException.class, () -> service.createPayment(unsupported));
        service.updateMerchant(merchant.merchant().pid(), new EpayMerchantSaveCmd("停用", false, merchant.merchant().callbackOrigins()));
        assertThrows(IllegalArgumentException.class, () -> service.createPayment(request(merchant, "disabled")));
        verifyNoInteractions(alipay);
    }

    @Test
    void simultaneousSameOrderCreatesOneAlipayPaymentAndConflictsAreRejected() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Future<EpayOrder>> results = new ArrayList<>();
            for (int index = 0; index < 24; index++) results.add(executor.submit(() -> { start.await(); return service.createPayment(request(merchant, "same")); }));
            start.countDown();
            String tradeNo = results.getFirst().get().tradeNo();
            for (var result : results) assertEquals(tradeNo, result.get().tradeNo());
        }
        verify(alipay, times(1)).createPayment(any());
        var conflict = request(merchant, "same"); conflict.put("money", "99.00"); signed(conflict, merchant.key());
        assertThrows(IllegalArgumentException.class, () -> service.createPayment(conflict));
        assertEquals(1, repository.orderCount(null));
    }

    @Test
    void retriesAfterFailedCreationReuseDurableOrderIdentity() {
        doThrow(new IllegalStateException("temporary"))
                .doAnswer(call -> new AlipayPaymentResult(((AlipayPaymentRequest) call.getArgument(0)).outTradeNo(), "form", "app", "seller")).when(alipay).createPayment(any());
        assertThrows(IllegalStateException.class, () -> service.createPayment(request(merchant, "retry-create")));
        var result = service.createPayment(request(merchant, "retry-create"));
        assertEquals(EpaySignature.tradeNo(merchant.merchant().pid(), "retry-create"), result.tradeNo());
        assertEquals(1, repository.orderCount(null));
    }

    @Test
    void merchantQueriesAndListsAreIsolated() {
        var order = service.createPayment(request(merchant, "owned"));
        var other = service.createMerchant(new EpayMerchantSaveCmd("other", true, List.of("https://merchant.example")));
        assertThrows(IllegalArgumentException.class, () -> service.api(Map.of("act", "order", "pid", other.merchant().pid(), "key", other.key(), "trade_no", order.tradeNo())));
        var otherList = service.api(Map.of("act", "orders", "pid", other.merchant().pid(), "key", other.key()));
        assertEquals(List.of(), otherList.get("data"));
        assertThrows(IllegalArgumentException.class, () -> service.api(Map.of("act", "order", "pid", merchant.merchant().pid(), "key", "wrong", "trade_no", order.tradeNo())));
        var query = service.api(Map.of("act", "order", "pid", merchant.merchant().pid(), "key", merchant.key(), "out_trade_no", "owned"));
        assertEquals(0, query.get("status")); assertFalse(query.containsKey("keyRef")); assertFalse(query.containsKey("payToken"));
    }

    @Test
    void onlyVerifiedExactAmountNotificationCanMarkOrderPaid() {
        var order = service.createPayment(request(merchant, "notify"));
        var invalid = notification(order); invalid.put("sign", "bad");
        assertThrows(IllegalArgumentException.class, () -> service.handleAlipayNotify(invalid));
        var wrongAmount = notification(order); wrongAmount.put("total_amount", "0.01");
        assertThrows(IllegalArgumentException.class, () -> service.handleAlipayNotify(wrongAmount));
        var waiting = notification(order); waiting.put("trade_status", "WAIT_BUYER_PAY"); service.handleAlipayNotify(waiting);
        assertFalse(repository.order(order.tradeNo()).orElseThrow().paid());
        service.handleAlipayNotify(notification(order));
        long paidAt = repository.order(order.tradeNo()).orElseThrow().paidAt(); now.addAndGet(1_000);
        service.handleAlipayNotify(notification(order));
        assertEquals(paidAt, repository.order(order.tradeNo()).orElseThrow().paidAt());
        var mismatch = notification(order); mismatch.put("trade_no", "another-alipay-trade");
        assertThrows(IllegalArgumentException.class, () -> service.handleAlipayNotify(mismatch));
    }

    @Test
    void notificationsSurviveRestartAndUseOriginalKeyAfterMerchantRotation() throws Exception {
        var order = service.createPayment(request(merchant, "restart")); service.handleAlipayNotify(notification(order));
        service.rotateKey(merchant.merchant().pid());
        service.updateMerchant(merchant.merchant().pid(), new EpayMerchantSaveCmd("停用", false, merchant.merchant().callbackOrigins()));
        when(callback.send(any(), anyList())).thenReturn(false, true);
        service.deliverDueNotifications();
        assertEquals(1, repository.order(order.tradeNo()).orElseThrow().notifyAttempts());
        var restarted = newService(); restarted.deliverDueNotifications(); verify(callback, times(1)).send(any(), anyList());
        now.addAndGet(30_000); restarted.deliverDueNotifications();
        assertTrue(repository.order(order.tradeNo()).orElseThrow().notifiedAt() > 0);
        restarted.deliverDueNotifications(); verify(callback, times(2)).send(any(), anyList());
        ArgumentCaptor<URI> target = ArgumentCaptor.forClass(URI.class); verify(callback, times(2)).send(target.capture(), anyList());
        var sent = query(target.getValue());
        assertTrue(EpaySignature.verify(sent, merchant.key())); assertEquals("中文+payload=1&test", sent.get("param"));
    }

    @Test
    void exhaustedNotificationsStopAndAdminCanQueueAgain() throws Exception {
        var order = service.createPayment(request(merchant, "exhaust")); service.handleAlipayNotify(notification(order));
        when(callback.send(any(), anyList())).thenReturn(false);
        for (int attempt = 0; attempt < 12; attempt++) { service.deliverDueNotifications(); now.addAndGet(3_600_001); }
        service.deliverDueNotifications(); verify(callback, times(12)).send(any(), anyList());
        service.retryNotification(order.tradeNo()); service.deliverDueNotifications(); verify(callback, times(13)).send(any(), anyList());
    }

    @Test
    void browserReturnNeverMarksPaidAndCheckoutRequiresCapability() {
        var order = service.createPayment(request(merchant, "browser"));
        assertNull(service.returnUrl(order.tradeNo()));
        assertFalse(repository.order(order.tradeNo()).orElseThrow().paid());
        assertThrows(IllegalArgumentException.class, () -> service.checkout(order.tradeNo(), "wrong-token"));
        assertTrue(service.checkout(order.tradeNo(), order.payToken()).contains("official"));
        service.handleAlipayNotify(notification(order));
        String returnUrl = service.returnUrl(order.tradeNo());
        assertTrue(returnUrl.startsWith("https://merchant.example/return?")); assertTrue(EpaySignature.verify(query(URI.create(returnUrl)), merchant.key()));
    }

    @Test
    void merchantOriginsCannotBeEscapedByUrlParsingOrDuplicateProtocolQuery() {
        for (String url : List.of("https://evil.example/notify", "https://merchant.example.evil.example/notify", "https://merchant.example@evil.example/", "https://merchant.example:8443/", "file:///etc/passwd", "https://merchant.example/notify?%73ign=x", "https://merchant.example/#fragment")) {
            assertThrows(IllegalArgumentException.class, () -> CallbackPolicy.validate(url, merchant.merchant().callbackOrigins()), url);
        }
        assertEquals("https://merchant.example/notify", CallbackPolicy.validate("https://merchant.example/notify", merchant.merchant().callbackOrigins()));
    }

    @Test
    void dnsResolverRejectsInternalReservedAndTransitionAddresses() throws Exception {
        for (String ip : List.of("127.0.0.1", "10.0.0.1", "172.16.0.1", "192.168.1.1", "169.254.169.254", "100.64.1.1", "0.0.0.0", "224.0.0.1", "198.18.0.1", "::1", "fc00::1", "fe80::1", "2001:db8::1", "2002:7f00:1::1")) {
            assertFalse(PublicCallbackClient.isPublic(InetAddress.getByName(ip)), ip);
        }
        assertTrue(PublicCallbackClient.isPublic(InetAddress.getByName("8.8.8.8")));
        assertTrue(PublicCallbackClient.isPublic(InetAddress.getByName("2606:4700:4700::1111")));
    }

    @Test
    void formDecodingRejectsAmbiguousDuplicateParameters() {
        var duplicate = new PluginHttpRequest("POST", "/mapi.php", Map.of("Content-Type", List.of("application/x-www-form-urlencoded")), Map.of(), "pid=1&pid=2", null);
        assertThrows(IllegalArgumentException.class, () -> EpayParameters.read(duplicate));
        var acrossQuery = new PluginHttpRequest("POST", "/mapi.php", duplicate.headers(), Map.of("pid", List.of("1")), "pid=2", null);
        assertThrows(IllegalArgumentException.class, () -> EpayParameters.read(acrossQuery));
        var encoded = new PluginHttpRequest("POST", "/mapi.php", duplicate.headers(), Map.of(), "name=%E4%B8%AD%E6%96%87%2B%26%3D", null);
        assertEquals("中文+&=", EpayParameters.read(encoded).get("name"));
    }

    @Test
    void publicErrorsAndAlipayAcknowledgementUseProtocolResponses() {
        var http = new EpayHttpFacade(service);
        var invalid = new PluginHttpRequest("POST", "/mapi.php", Map.of(), Map.of(), null, null);
        var result = http.apiPay(invalid);
        assertFalse(result.wrapped()); assertEquals(-1, ((Map<?, ?>) result.body()).get("code"));
        var notify = http.alipayNotify(invalid); assertEquals("failure", notify.body()); assertFalse(notify.wrapped());
    }

    @Test
    void allAdminEndpointsArePermissionProtectedAndDtosDoNotContainSecrets() {
        for (var method : EpayAdminController.class.getDeclaredMethods()) {
            var endpoint = method.getAnnotation(PluginHttpEndpoint.class);
            if (endpoint != null) { assertTrue(endpoint.path().startsWith("/admin/")); assertFalse(endpoint.permission().isBlank()); }
        }
        var dto = new EpayWebAssembler().merchant(merchant.merchant());
        assertFalse(dto.containsKey("keyRef")); assertFalse(dto.containsKey("key"));
        assertTrue(documentsData.values().stream().noneMatch(document -> document.containsValue(merchant.key())));
    }

    @Test
    void merchantPickerSearchFiltersTotalAndPagesOnTheServer() {
        service.createMerchant(new EpayMerchantSaveCmd("另一平台", true, List.of("https://other.example")));
        assertEquals(1, service.merchantCount("外部"));
        assertEquals(merchant.merchant().pid(), service.merchants(1, 10, "外部").getFirst().pid());
        assertTrue(service.merchants(2, 1, "外部").isEmpty());
    }

    private Map<String, String> query(URI uri) {
        var result = new LinkedHashMap<String, String>();
        for (String part : uri.getRawQuery().split("&")) {
            String[] fields = part.split("=", 2);
            result.put(URLDecoder.decode(fields[0], StandardCharsets.UTF_8), URLDecoder.decode(fields[1], StandardCharsets.UTF_8));
        }
        return result;
    }

    @Test
    void legacyMerchantDocumentsDefaultToPublicNetworkOnly() {
        Map<String, Object> document = documentsData.get("merchants/" + merchant.merchant().pid());
        document.remove("privateCallbackAddresses");
        assertTrue(repository.merchant(merchant.merchant().pid()).orElseThrow().privateCallbackAddresses().isEmpty());
    }

    @Test
    void privatePolicyIsMerchantScopedPreservedByKeyRotationAndRevocable() throws Exception {
        String pid = merchant.merchant().pid();
        service.updateMerchant(pid, new EpayMerchantSaveCmd("外部平台", true, merchant.merchant().callbackOrigins(), List.of("192.168.10.20")));
        service.updateMerchant(pid, new EpayMerchantSaveCmd("改名", true, merchant.merchant().callbackOrigins()));
        var credentials = service.rotateKey(pid);
        assertEquals(List.of("192.168.10.20"), credentials.merchant().privateCallbackAddresses());
        var order = service.createPayment(request(credentials, "private-route"));
        service.handleAlipayNotify(notification(order));
        when(callback.send(any(), anyList())).thenReturn(false);
        service.deliverDueNotifications();
        verify(callback).send(any(), eq(List.of("192.168.10.20")));
        service.updateMerchant(pid, new EpayMerchantSaveCmd("改名", true, merchant.merchant().callbackOrigins(), List.of()));
        service.retryNotification(order.tradeNo());
        service.deliverDueNotifications();
        verify(callback).send(any(), eq(List.of()));
    }

    @Test
    void notificationFailureRetainsActionableReasonWithoutSignedUrl() throws Exception {
        var order = service.createPayment(request(merchant, "private-error"));
        service.handleAlipayNotify(notification(order));
        String safeReason = "回调域名解析为受限地址，请在商户中登记实际使用的可信内网 IP";
        when(callback.send(any(), anyList())).thenThrow(new online.yudream.base.plugin.epay.application.EpayCallbackAddressException(safeReason));
        service.deliverDueNotifications();
        var saved = repository.order(order.tradeNo()).orElseThrow();
        assertEquals(safeReason, saved.notifyError());
        assertEquals(0, saved.notifiedAt());
        assertEquals(1, saved.notifyAttempts());
        assertTrue(saved.paid());
    }
}
