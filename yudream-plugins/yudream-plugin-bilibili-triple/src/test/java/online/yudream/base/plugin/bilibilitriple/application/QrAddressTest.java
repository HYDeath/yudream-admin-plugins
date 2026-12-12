package online.yudream.base.plugin.bilibilitriple.application;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QrAddressTest {
    @Test void acceptsOnlyMatchingOfficialQr() {
        String url = "https://account.bilibili.com/h5/account-h5/auth/scan-web?navhide=1&callback=close&qrcode_key=test";
        assertTrue(BilibiliClient.validQr(url, "test"));
        assertFalse(BilibiliClient.validQr(url, "other"));
        assertFalse(BilibiliClient.validQr(url.replace(".com/", ".com.example.org/"), "test"));
        assertFalse(BilibiliClient.validQr(url.replace("close", "https://example.org"), "test"));
        assertFalse(BilibiliClient.validQr(url + "&qrcode_key=test", "test"));
        assertFalse(BilibiliClient.validQr(url.replace("https:", "http:"), "test"));
    }
}
