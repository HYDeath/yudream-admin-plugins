package online.yudream.base.plugin.epay.domain;

import java.net.URI;
import java.net.URLDecoder;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class CallbackPolicy {
    private static final Set<String> RESERVED = Set.of("pid", "trade_no", "out_trade_no", "type", "name", "money", "trade_status", "param", "sign", "sign_type");
    private CallbackPolicy() { }

    /** Only explicit RFC 1918 / IPv6 ULA literals may be trusted; never resolve names while saving config. */
    public static List<String> privateAddresses(List<String> values) {
        if (values == null) return List.of();
        if (values.size() > 20) throw new IllegalArgumentException("可信内网回调 IP 最多填写 20 个");
        return values.stream().map(value -> {
            String text = value == null ? "" : value.trim();
            try {
                InetAddress address;
                if (text.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) {
                    String[] parts = text.split("\\.");
                    byte[] bytes = new byte[4];
                    for (int i = 0; i < 4; i++) {
                        int part = Integer.parseInt(parts[i]);
                        if (part > 255) throw new IllegalArgumentException();
                        bytes[i] = (byte) part;
                    }
                    address = InetAddress.getByAddress(bytes);
                } else if (text.contains(":") && text.length() <= 45 && text.matches("[0-9a-fA-F:]+")) {
                    address = InetAddress.getByName(text);
                } else throw new IllegalArgumentException();
                if (!isPrivateAddress(address)) throw new IllegalArgumentException();
                return address.getHostAddress();
            } catch (IllegalArgumentException | UnknownHostException ex) {
                throw new IllegalArgumentException("可信回调 IP 须为具体的内网地址，不接受域名、网段、回环或链路本地地址");
            }
        }).distinct().toList();
    }

    public static boolean isPrivateAddress(InetAddress address) {
        byte[] ip = address.getAddress();
        int a = ip[0] & 255, b = ip[1] & 255;
        return ip.length == 4 ? a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168)
                : (a & 0xfe) == 0xfc;
    }

    public static String origin(String value) {
        URI uri = parse(value);
        if (uri.getRawQuery() != null || (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath()))) {
            throw new IllegalArgumentException("回调来源只能填写协议与域名");
        }
        return origin(uri);
    }

    public static String validate(String value, List<String> origins) {
        URI uri = parse(value);
        if (!origins.contains(origin(uri))) throw new IllegalArgumentException("回调地址不在商户允许的来源内");
        if (uri.getRawQuery() != null) {
            Set<String> names = new java.util.HashSet<>();
            for (String part : uri.getRawQuery().split("&")) {
                String name = URLDecoder.decode(part.split("=", 2)[0], StandardCharsets.UTF_8);
                if (RESERVED.contains(name) || name.isBlank() || !names.add(name)) throw new IllegalArgumentException("回调地址不能包含支付协议参数或重复参数");
            }
        }
        return uri.toASCIIString();
    }

    private static URI parse(String value) {
        if (value == null || value.isBlank() || value.length() > 2048) throw new IllegalArgumentException("回调地址不能为空或过长");
        URI uri;
        try { uri = URI.create(value); }
        catch (IllegalArgumentException ex) { throw new IllegalArgumentException("回调地址格式不正确"); }
        String scheme = uri.getScheme();
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                || !("https".equals(scheme) || "http".equals(scheme))
                || (uri.getPort() != -1 && uri.getPort() != ("https".equals(scheme) ? 443 : 80))) {
            throw new IllegalArgumentException("回调地址须为 HTTP/HTTPS 标准端口的完整地址");
        }
        return uri;
    }

    private static String origin(URI uri) {
        return uri.getScheme() + "://" + uri.getHost().toLowerCase(Locale.ROOT);
    }
}
