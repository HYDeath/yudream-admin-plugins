package online.yudream.plugin.websitebridge.application;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.ByteArrayOutputStream;

/**
 * Minimal Minecraft Java Edition status ping (protocol 47+ handshake, status request).
 *
 * <p>Implemented inline instead of depending on the minecraft-server plugin's internal service,
 * because that plugin does not expose live status to other plugins and its JAR is versioned
 * independently of this repository.</p>
 */
public final class ServerPing {
    public record Result(boolean online, int players, int max, String version, String error) {}

    private ServerPing() {}

    public static Result ping(String host, int port, int timeoutMillis, int maxPayload) {
        long started = System.nanoTime();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMillis);
            socket.setSoTimeout(timeoutMillis);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());

            ByteArrayOutputStream handshake = new ByteArrayOutputStream();
            DataOutputStream handshakeOut = new DataOutputStream(handshake);
            writeVarInt(handshakeOut, 0x00);
            writeVarInt(handshakeOut, 47);
            writeString(handshakeOut, host);
            handshakeOut.writeShort(port);
            writeVarInt(handshakeOut, 1);
            writeVarInt(out, handshake.size());
            out.write(handshake.toByteArray());
            writeVarInt(out, 1);
            writeVarInt(out, 0x00);
            out.flush();

            int length = readVarInt(in);
            if (length <= 0 || length > maxPayload) return new Result(false, 0, 0, null, "响应长度异常");
            int packetId = readVarInt(in);
            if (packetId != 0x00) return new Result(false, 0, 0, null, "非状态响应");
            String payload = readString(in, maxPayload);
            if (System.nanoTime() - started > timeoutMillis * 1_000_000L) {
                return new Result(false, 0, 0, null, "响应超时");
            }
            return parse(payload);
        } catch (Exception e) {
            return new Result(false, 0, 0, null, e.getClass().getSimpleName());
        }
    }

    /** The status JSON is small and flat enough that a targeted scan beats pulling in a JSON dep. */
    public static Result parse(String payload) {
        Integer online = integer(payload, "\"online\"");
        Integer max = integer(payload, "\"max\"");
        String version = string(payload, "\"name\"");
        if (online == null || max == null) return new Result(true, 0, 0, version, null);
        return new Result(true, Math.max(0, online), Math.max(0, max), version, null);
    }

    private static Integer integer(String text, String key) {
        int at = text.indexOf(key);
        if (at < 0) return null;
        int colon = text.indexOf(':', at + key.length());
        if (colon < 0) return null;
        int end = colon + 1;
        while (end < text.length() && "-0123456789".indexOf(text.charAt(end)) < 0) end++;
        int start = end;
        while (end < text.length() && Character.isDigit(text.charAt(end))) end++;
        if (start == end) return null;
        try {
            return Integer.parseInt(text.substring(start, end));
        } catch (NumberFormatException malformed) {
            return null;
        }
    }

    private static String string(String text, String key) {
        int at = text.indexOf(key);
        if (at < 0) return null;
        int colon = text.indexOf(':', at + key.length());
        int quote = colon < 0 ? -1 : text.indexOf('"', colon + 1);
        if (quote < 0) return null;
        int close = text.indexOf('"', quote + 1);
        return close < 0 ? null : text.substring(quote + 1, close);
    }

    private static void writeVarInt(DataOutputStream out, int value) throws java.io.IOException {
        int remaining = value;
        do {
            int current = remaining & 0x7F;
            remaining >>>= 7;
            if (remaining != 0) current |= 0x80;
            out.write(current);
        } while (remaining != 0);
    }

    private static int readVarInt(DataInputStream in) throws java.io.IOException {
        int value = 0;
        int position = 0;
        while (true) {
            int current = in.readByte();
            value |= (current & 0x7F) << position;
            if ((current & 0x80) == 0) return value;
            position += 7;
            if (position >= 32) throw new java.io.IOException("VarInt 过长");
        }
    }

    private static void writeString(DataOutputStream out, String value) throws java.io.IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in, int maxPayload) throws java.io.IOException {
        int length = readVarInt(in);
        if (length < 0 || length > maxPayload) throw new java.io.IOException("字符串长度异常");
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
