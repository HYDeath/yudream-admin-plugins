package online.yudream.base.plugin.alipay.application.service;

import online.yudream.base.plugin.alipay.domain.valobj.AlipayConfig;
import online.yudream.base.plugin.alipay.infrastructure.service.AlipayGatewayService;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class AlipayNotifySignatureTest {
    @Test
    void verifiesRealRsa2SignatureWhileDisabledAndRejectsTamperingAndDowngrade() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
        var pair = generator.generateKeyPair();
        var config = new AlipayConfig("app", "2088000000000001", null,
                Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()), null, null, null, "RSA2", "UTF-8", false);
        var parameters = new LinkedHashMap<>(Map.of("out_trade_no", "order-1", "trade_no", "alipay-1", "total_amount", "10.00", "trade_status", "TRADE_SUCCESS", "app_id", "app", "seller_id", "2088000000000001"));
        String canonical = new TreeMap<>(parameters).entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("&"));
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate()); signer.update(canonical.getBytes(StandardCharsets.UTF_8));
        parameters.put("sign", Base64.getEncoder().encodeToString(signer.sign())); parameters.put("sign_type", "RSA2");
        var gateway = new AlipayGatewayService();
        assertTrue(gateway.verifyNotify(config, new LinkedHashMap<>(parameters)));
        var tampered = new LinkedHashMap<>(parameters); tampered.put("total_amount", "100.00");
        assertFalse(gateway.verifyNotify(config, tampered));
        var downgrade = new LinkedHashMap<>(parameters); downgrade.put("sign_type", "RSA");
        assertFalse(gateway.verifyNotify(config, downgrade));
    }
}
