package online.yudream.base.plugin.geetest.application;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 离线兜底：本地挑战（proof-of-work）+ 一次性票据。
 *
 * <p>极验服务不可达时必须还能「一次一验」，所以离线模式退化为客户端算力挑战：
 * 服务端发 prefix 与难度 d，客户端找一个 nonce 使 {@code sha256(prefix + ":" + nonce)}
 * 的十六进制前缀有 d 个 0。这对正常用户是毫秒级开销，对批量脚本是实打实的成本；
 * 难度可后台调，不需要联网、不需要密钥。</p>
 *
 * <p>挑战同样入库并只能消费一次（CAS），消费成功才签发票据，杜绝「一次挑战换多张票」。</p>
 */
public class GeetestChallengeService {

    public static final String COLLECTION = "geetest_challenges";
    private static final SecureRandom RANDOM = new SecureRandom();
    /** 挑战有效期：够用户算完，又不至于被囤积。 */
    private static final int CHALLENGE_TTL_SECONDS = 180;
    public static final int MIN_DIFFICULTY = 3;
    public static final int MAX_DIFFICULTY = 6;

    private final PluginDocumentStore documents;

    public GeetestChallengeService(PluginDocumentStore documents) {
        this.documents = documents;
    }

    /** 签发挑战。difficulty 为需要的十六进制前导零个数。 */
    public Challenge issue(String subjectKey, int difficulty) {
        int level = Math.min(MAX_DIFFICULTY, Math.max(MIN_DIFFICULTY, difficulty));
        String challengeId = HexFormat.of().formatHex(randomBytes(16));
        String prefix = HexFormat.of().formatHex(randomBytes(8));
        long now = System.currentTimeMillis();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("subjectKey", subjectKey);
        doc.put("prefix", prefix);
        doc.put("difficulty", level);
        doc.put("issuedAtMillis", now);
        doc.put("expiresAtMillis", now + CHALLENGE_TTL_SECONDS * 1000L);
        doc.put("consumed", 0);
        documents.save(COLLECTION, challengeId, doc);
        return new Challenge(challengeId, prefix, level, CHALLENGE_TTL_SECONDS, doc.get("expiresAtMillis"));
    }

    /**
     * 校验并消费挑战。
     *
     * @return 通过返回 empty，否则返回可读失败原因
     */
    public Optional<String> solve(String challengeId, String subjectKey, String nonce) {
        if (challengeId == null || challengeId.isBlank()) {
            return Optional.of("挑战标识为空");
        }
        Optional<Map<String, Object>> found = documents.findById(COLLECTION, challengeId);
        if (found.isEmpty()) {
            return Optional.of("挑战不存在或已失效");
        }
        Map<String, Object> doc = found.get();
        long now = System.currentTimeMillis();
        if (number(doc.get("expiresAtMillis")) <= now) {
            documents.delete(COLLECTION, challengeId);
            return Optional.of("挑战已过期，请重新验证");
        }
        if (!subjectKey.equals(String.valueOf(doc.get("subjectKey")))) {
            return Optional.of("挑战与注册主体不匹配");
        }
        String prefix = String.valueOf(doc.get("prefix"));
        int difficulty = (int) number(doc.get("difficulty"));
        if (!proofValid(prefix, nonce, difficulty)) {
            return Optional.of("人机校验未通过");
        }
        Map<String, Object> consumed = new LinkedHashMap<>(doc);
        consumed.put("consumed", 1);
        consumed.put("consumedAtMillis", now);
        if (!documents.updateIfFieldAtMost(COLLECTION, challengeId, "consumed", 0, consumed)) {
            return Optional.of("挑战已被使用，请重新验证");
        }
        return Optional.empty();
    }

    /** 校验 proof-of-work：要求 sha256(prefix:nonce) 的十六进制以 difficulty 个 0 开头。 */
    public static boolean proofValid(String prefix, String nonce, int difficulty) {
        if (prefix == null || nonce == null || nonce.isBlank()) {
            return false;
        }
        String digest = sha256Hex(prefix + ":" + nonce.trim());
        for (int i = 0; i < difficulty; i++) {
            if (digest.charAt(i) != '0') {
                return false;
            }
        }
        return true;
    }

    public static String sha256Hex(String value) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static byte[] randomBytes(int count) {
        byte[] bytes = new byte[count];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static long number(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return value == null ? 0L : Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** 下发给前端的挑战参数。 */
    public record Challenge(String challengeId, String prefix, int difficulty, int ttlSeconds, Object expiresAtMillis) {
    }
}
