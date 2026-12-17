package online.yudream.base.plugin.ymcl.interfaces.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 用 Minecraft services access_token 取正版档案（GET https://api.minecraftservices.com/minecraft/profile）。
 * <p>
 * <b>强制 IPv4</b>：只连 DNS 解析出的 A 记录（旧后端「转正版失败:」即 IPv6 路由不可达导致超时且异常消息为空）。
 * 用原始 socket 连 IPv4 地址，再在其上建 TLS（SNI 与证书主机名校验仍按 api.minecraftservices.com），
 * 整个请求（连接 + 握手 + 读取）共享一个 {@value #BUDGET_MILLIS} ms 预算。
 */
public final class YmclMojangProfileClient implements YmclOfficialResolveController.ProfileFetcher {

    static final String HOST = "api.minecraftservices.com";
    static final String PATH = "/minecraft/profile";
    static final int BUDGET_MILLIS = 5_000;
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();

    public interface Resolver {
        InetAddress[] resolve(String host) throws IOException;
    }

    private final Resolver resolver;

    public YmclMojangProfileClient() {
        this(InetAddress::getAllByName);
    }

    YmclMojangProfileClient(Resolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public YmclOfficialResolveController.OfficialProfile fetch(String accessToken)
            throws YmclOfficialResolveController.InvalidTokenException, YmclOfficialResolveController.NoProfileException,
            YmclOfficialResolveController.UpstreamException {
        long deadline = System.currentTimeMillis() + BUDGET_MILLIS;
        List<InetAddress> v4 = new ArrayList<>();
        try {
            for (InetAddress address : resolver.resolve(HOST)) {
                if (address instanceof Inet4Address) v4.add(address);
            }
        } catch (IOException error) {
            throw new YmclOfficialResolveController.UpstreamException("DNS 解析失败 " + HOST, error);
        }
        if (v4.isEmpty()) throw new YmclOfficialResolveController.UpstreamException("没有 IPv4 地址: " + HOST);
        Response response = null;
        IOException last = null;
        for (InetAddress address : v4.subList(0, Math.min(2, v4.size()))) {
            if (remaining(deadline) <= 0) break;
            try {
                response = get((Inet4Address) address, accessToken, deadline);
                break;
            } catch (IOException error) {
                last = error;
            }
        }
        if (response == null) {
            throw new YmclOfficialResolveController.UpstreamException(
                    last == null ? "请求超时（" + BUDGET_MILLIS + " ms）" : "请求失败", last);
        }
        return interpret(response);
    }

    static YmclOfficialResolveController.OfficialProfile interpret(Response response)
            throws YmclOfficialResolveController.InvalidTokenException, YmclOfficialResolveController.NoProfileException,
            YmclOfficialResolveController.UpstreamException {
        if (response.status() == 401 || response.status() == 403) {
            throw new YmclOfficialResolveController.InvalidTokenException("Mojang HTTP " + response.status());
        }
        if (response.status() == 404) {
            throw new YmclOfficialResolveController.NoProfileException("该微软账号没有 Minecraft 档案");
        }
        if (response.status() != 200) {
            throw new YmclOfficialResolveController.UpstreamException("Mojang HTTP " + response.status());
        }
        JsonNode node;
        try {
            node = JSON.readTree(response.body());
        } catch (IOException error) {
            throw new YmclOfficialResolveController.UpstreamException("Mojang 响应不是 JSON", error);
        }
        String id = node == null ? "" : node.path("id").asText("").replace("-", "").toLowerCase(Locale.ROOT);
        String name = node == null ? "" : node.path("name").asText("");
        if (!id.matches("[0-9a-f]{32}") || !name.matches("[A-Za-z0-9_]{1,16}")) {
            throw new YmclOfficialResolveController.UpstreamException("Mojang 档案字段无效");
        }
        return new YmclOfficialResolveController.OfficialProfile(id, name);
    }

    record Response(int status, byte[] body) {}

    private static long remaining(long deadline) {
        return deadline - System.currentTimeMillis();
    }

    private static int timeout(long deadline) throws IOException {
        long left = remaining(deadline);
        if (left <= 0) throw new java.net.SocketTimeoutException("超过 " + BUDGET_MILLIS + " ms 预算");
        return (int) Math.max(1, left);
    }

    private static Response get(Inet4Address address, String token, long deadline) throws IOException {
        SSLContext tls;
        try {
            tls = SSLContext.getDefault();
        } catch (GeneralSecurityException error) {
            throw new IOException("TLS 不可用", error);
        }
        try (Socket raw = new Socket()) {
            raw.connect(new InetSocketAddress(address, 443), timeout(deadline));
            raw.setSoTimeout(timeout(deadline));
            try (SSLSocket socket = (SSLSocket) tls.getSocketFactory().createSocket(raw, HOST, 443, true)) {
                SSLParameters parameters = socket.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                parameters.setServerNames(List.of(new SNIHostName(HOST)));
                socket.setSSLParameters(parameters);
                socket.setSoTimeout(timeout(deadline));
                socket.startHandshake();
                OutputStream out = socket.getOutputStream();
                out.write(("GET " + PATH + " HTTP/1.1\r\nHost: " + HOST + "\r\nAuthorization: Bearer " + token
                        + "\r\nAccept: application/json\r\nUser-Agent: YMCL-Adapter\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                InputStream in = socket.getInputStream();
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int read;
                while (true) {
                    socket.setSoTimeout(timeout(deadline));
                    read = in.read(chunk);
                    if (read < 0) break;
                    buffer.write(chunk, 0, read);
                    if (buffer.size() > MAX_RESPONSE_BYTES) throw new IOException("响应过大");
                }
                return parse(buffer.toByteArray());
            }
        }
    }

    /** 解析 HTTP/1.1 响应（Connection: close），支持 Content-Length 与 chunked。 */
    static Response parse(byte[] raw) throws IOException {
        int split = indexOf(raw, "\r\n\r\n".getBytes(StandardCharsets.US_ASCII), 0);
        if (split < 0) throw new IOException("响应头不完整");
        String[] head = new String(raw, 0, split, StandardCharsets.ISO_8859_1).split("\r\n");
        String[] statusLine = head[0].split(" ", 3);
        if (statusLine.length < 2 || !statusLine[0].startsWith("HTTP/")) throw new IOException("状态行无效");
        int status;
        try {
            status = Integer.parseInt(statusLine[1]);
        } catch (NumberFormatException error) {
            throw new IOException("状态码无效", error);
        }
        boolean chunked = false;
        int length = -1;
        for (int i = 1; i < head.length; i++) {
            int colon = head[i].indexOf(':');
            if (colon <= 0) continue;
            String name = head[i].substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = head[i].substring(colon + 1).trim();
            if (name.equals("transfer-encoding") && value.toLowerCase(Locale.ROOT).contains("chunked")) chunked = true;
            if (name.equals("content-length")) {
                try {
                    length = Integer.parseInt(value);
                } catch (NumberFormatException ignored) {
                    length = -1;
                }
            }
        }
        int start = split + 4;
        if (chunked) return new Response(status, dechunk(raw, start));
        int end = length >= 0 ? Math.min(raw.length, start + length) : raw.length;
        byte[] body = new byte[Math.max(0, end - start)];
        System.arraycopy(raw, start, body, 0, body.length);
        return new Response(status, body);
    }

    private static byte[] dechunk(byte[] raw, int position) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] crlf = "\r\n".getBytes(StandardCharsets.US_ASCII);
        while (true) {
            int lineEnd = indexOf(raw, crlf, position);
            if (lineEnd < 0) throw new IOException("chunk 头不完整");
            String sizeText = new String(raw, position, lineEnd - position, StandardCharsets.US_ASCII).split(";", 2)[0].trim();
            int size;
            try {
                size = Integer.parseInt(sizeText, 16);
            } catch (NumberFormatException error) {
                throw new IOException("chunk 长度无效", error);
            }
            position = lineEnd + 2;
            if (size == 0) return body.toByteArray();
            if (position + size > raw.length) throw new IOException("chunk 不完整");
            body.write(raw, position, size);
            position += size + 2;
        }
    }

    private static int indexOf(byte[] data, byte[] pattern, int from) {
        outer:
        for (int i = Math.max(0, from); i <= data.length - pattern.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) continue outer;
            }
            return i;
        }
        return -1;
    }
}
