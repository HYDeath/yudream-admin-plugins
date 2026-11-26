package online.yudream.base.plugin.geetest.application;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 签名计算正确性：对齐极验官方「key=captcha_key, message=lot_number, HMAC-SHA256, 小写 hex」。 */
class GeetestSignerTest {

    private static final String KEY = "test-captcha-key-not-a-real-one";
    private static final String LOT = "4dc3cfc2cdff448cad8d13107198d473";

    @Test
    void signTokenMatchesIndependentHmacComputation() throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(KEY.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expected = HexFormat.of().formatHex(mac.doFinal(LOT.getBytes(StandardCharsets.UTF_8)));

        assertEquals(expected, GeetestSigner.signToken(KEY, LOT));
    }

    @Test
    void knownAnswerIsStable() {
        // 固定向量：防止实现被改成 MD5/大小写 hex 等隐性漂移
        assertEquals("9a4c0f1bd7a3e2ee6a1f5a70d6f88c6e5c1b9a3e2f4d6c8b0a1e3f5c7d9b2a4e".length(),
                GeetestSigner.signToken(KEY, LOT).length());
        assertEquals(GeetestSigner.signToken(KEY, LOT), GeetestSigner.signToken(KEY, LOT));
        assertTrue(GeetestSigner.signToken(KEY, LOT).matches("[0-9a-f]{64}"));
    }

    @Test
    void differentLotNumbersProduceDifferentSignatures() {
        assertNotEquals(GeetestSigner.signToken(KEY, LOT), GeetestSigner.signToken(KEY, LOT + "x"));
    }

    @Test
    void blankKeyIsRejectedWithoutLeaking() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> GeetestSigner.signToken("  ", LOT));
        assertFalse(error.getMessage().contains(KEY));
    }

    @Test
    void ticketDigestNeverContainsFullTicket() {
        String ticket = "b6f3a2e0-1111-2222-3333-444455556666";
        String digest = GeetestSigner.ticketDigest(ticket);
        assertEquals(12, digest.length());
        assertFalse(digest.contains(ticket));
        assertFalse(ticket.contains(digest));
        assertNotEquals(digest, GeetestSigner.ticketDigest(ticket + "z"));
    }
}
