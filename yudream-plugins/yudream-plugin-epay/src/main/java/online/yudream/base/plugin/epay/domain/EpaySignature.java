package online.yudream.base.plugin.epay.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

public final class EpaySignature {
    private EpaySignature() { }

    public static String sign(Map<String, String> parameters, String key) {
        String canonical = new TreeMap<>(parameters).entrySet().stream()
                .filter(e -> !e.getKey().equals("sign") && !e.getKey().equals("sign_type"))
                .filter(e -> e.getValue() != null && !e.getValue().isEmpty())
                .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("&"));
        return digest("MD5", canonical + key);
    }

    public static boolean verify(Map<String, String> parameters, String key) {
        if (!"MD5".equalsIgnoreCase(parameters.getOrDefault("sign_type", "MD5"))) return false;
        String signature = parameters.get("sign");
        return signature != null && signature.matches("[a-fA-F0-9]{32}")
                && same(sign(parameters, key), signature.toLowerCase(java.util.Locale.ROOT));
    }

    public static boolean same(String left, String right) {
        return left != null && right != null && MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
    }

    public static String tradeNo(String pid, String outTradeNo) {
        return "EP" + digest("SHA-256", pid + "\0" + outTradeNo).substring(0, 40);
    }

    private static String digest(String algorithm, String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
