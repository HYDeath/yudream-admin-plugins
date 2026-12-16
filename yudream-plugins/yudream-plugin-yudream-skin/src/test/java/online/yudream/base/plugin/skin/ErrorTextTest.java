package online.yudream.base.plugin.skin;

import online.yudream.base.plugin.skin.infrastructure.official.ErrorText;
import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ErrorTextTest {

    @Test
    void nullMessagesNeverLeak() {
        assertEquals("无法连接 Xbox 服务", ErrorText.detail(new ConnectException(), "Xbox"));
        assertEquals("连接 Mojang 超时", ErrorText.detail(new RuntimeException(new HttpConnectTimeoutException(null)), "Mojang"));
        assertEquals("操作失败（NullPointerException）", ErrorText.message(new NullPointerException()));
        assertEquals("inner", ErrorText.message(new IllegalStateException((String) null, new RuntimeException("inner"))));
        assertEquals("plain", ErrorText.detail(new IllegalStateException("plain"), "Xbox"));
    }
}
