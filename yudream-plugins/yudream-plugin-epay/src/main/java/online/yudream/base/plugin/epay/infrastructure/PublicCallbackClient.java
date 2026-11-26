package online.yudream.base.plugin.epay.infrastructure;

import online.yudream.base.plugin.epay.application.EpayCallbackSender;
import online.yudream.base.plugin.epay.application.EpayCallbackException;
import online.yudream.base.plugin.epay.application.EpayCallbackAddressException;
import online.yudream.base.plugin.epay.domain.CallbackPolicy;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.config.RegistryBuilder;
import org.apache.http.conn.socket.ConnectionSocketFactory;
import org.apache.http.conn.socket.PlainConnectionSocketFactory;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Resolve and validate in the socket connection path, so DNS is never checked then resolved a second time. */
public final class PublicCallbackClient implements EpayCallbackSender, AutoCloseable {
    private final Set<CloseableHttpClient> active = new HashSet<>();
    private boolean closed;

    private synchronized CloseableHttpClient client(List<String> privateCallbackAddresses) throws IOException {
        if (closed) throw new IOException("回调客户端已关闭");
        List<String> trusted = CallbackPolicy.privateAddresses(privateCallbackAddresses);
        var registry = RegistryBuilder.<ConnectionSocketFactory>create()
                .register("http", PlainConnectionSocketFactory.getSocketFactory())
                .register("https", SSLConnectionSocketFactory.getSystemSocketFactory()).build();
        var connections = new PoolingHttpClientConnectionManager(registry, host -> {
            return validateAddresses(InetAddress.getAllByName(host), trusted);
        });
        connections.setMaxTotal(8);
        CloseableHttpClient client = HttpClients.custom().setConnectionManager(connections)
                .disableRedirectHandling().disableAutomaticRetries().disableCookieManagement().disableContentCompression()
                .setDefaultRequestConfig(RequestConfig.custom().setConnectTimeout(3000).setSocketTimeout(5000)
                        .setConnectionRequestTimeout(1000).build()).build();
        active.add(client);
        return client;
    }

    @Override
    public boolean send(URI target, List<String> privateCallbackAddresses) throws IOException {
        // A connection belongs to this attempt's policy. Revoking an IP cannot reuse an older trusted connection.
        CloseableHttpClient client = client(privateCallbackAddresses);
        try (client; var response = client.execute(new HttpGet(target))) {
            int status = response.getStatusLine().getStatusCode();
            if (status != 200) throw new EpayCallbackException("商户回调返回 HTTP " + status + (status >= 300 && status < 400 ? "，请填写最终地址（不跟随跳转）" : ""));
            if (response.getEntity() == null) throw new EpayCallbackException("商户回调应答为空，须返回 success");
            try (var input = response.getEntity().getContent()) {
                byte[] body = input.readNBytes(65);
                if (body.length > 64 || !"success".equals(new String(body, StandardCharsets.UTF_8).trim())) {
                    throw new EpayCallbackException("商户回调应答不是 success，请检查商户验签与订单处理");
                }
                return true;
            }
        } finally {
            synchronized (this) { active.remove(client); }
        }
    }

    static InetAddress[] validateAddresses(InetAddress[] addresses, List<String> trusted) throws EpayCallbackAddressException {
        if (addresses.length == 0) throw new EpayCallbackAddressException("回调域名未解析到 IP 地址");
        for (InetAddress address : addresses) {
            if (!isPublic(address) && !(CallbackPolicy.isPrivateAddress(address) && trusted.contains(address.getHostAddress()))) {
                throw new EpayCallbackAddressException("回调域名解析为受限地址，请在商户中登记实际使用的可信内网 IP");
            }
        }
        return addresses;
    }

    public static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] ip = address.getAddress();
        int a = ip[0] & 255, b = ip[1] & 255;
        if (ip.length == 4) {
            int c = ip[2] & 255;
            return a != 0 && a != 10 && a != 127 && a < 224
                    && !(a == 100 && b >= 64 && b <= 127) && !(a == 169 && b == 254)
                    && !(a == 172 && b >= 16 && b <= 31) && !(a == 192 && b == 168)
                    && !(a == 192 && b == 0) && !(a == 198 && (b == 18 || b == 19))
                    && !(a == 198 && b == 51 && c == 100) && !(a == 203 && b == 0 && c == 113);
        }
        // Only native global unicast IPv6; exclude documentation and transition/tunneling ranges.
        return (a & 0xe0) == 0x20 && !(a == 0x20 && b == 0x02)
                && !(a == 0x20 && b == 0x01 && ((ip[2] & 255) < 2 || ((ip[2] & 255) == 0x0d && (ip[3] & 255) == 0xb8)));
    }

    @Override public synchronized void close() throws IOException {
        closed = true;
        IOException failure = null;
        for (CloseableHttpClient client : active) {
            try { client.close(); } catch (IOException ex) { failure = ex; }
        }
        active.clear();
        if (failure != null) throw failure;
    }
}
