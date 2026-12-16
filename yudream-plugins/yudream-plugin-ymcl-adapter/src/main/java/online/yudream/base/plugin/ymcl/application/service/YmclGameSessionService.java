package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 启动器游戏会话：YMCL 拉起的游戏进程存活期间登记一条会话，YGLogin 进服前据此决定是否走
 * 官网 Yggdrasil 在线验证（免密）。会话只活在内存里，最后一次登记/心跳超过 {@link #TTL_SECONDS}
 * 即失效（崩溃、kill -9 也会自然过期）；宿主重启后心跳返回 404，启动器重新登记即可。
 *
 * <p>会话只决定「这次连接要不要求客户端出示官网会话」，身份仍由 hasJoined 证明：
 * 他人即使在会话期内冒用此名，也会因没有该角色的官网会话而失败，不能借此进服。</p>
 */
public final class YmclGameSessionService {

    public static final long HEARTBEAT_SECONDS = 60;
    public static final long TTL_SECONDS = 180;
    static final int MAX_PER_USER = 16;
    private static final String TOKEN_COLLECTION = "ymcl_game_session_bridge";
    private static final String TOKEN_DOC = "token";
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final class Entry {
        final String id;
        final long userId;
        final String profileUuid;
        volatile long lastSeen;

        Entry(String id, long userId, String profileUuid, long lastSeen) {
            this.id = id;
            this.userId = userId;
            this.profileUuid = profileUuid;
            this.lastSeen = lastSeen;
        }
    }

    private final ConcurrentHashMap<String, Entry> sessions = new ConcurrentHashMap<>();
    private final PluginDocumentStore documents;
    private final LongSupplier clock;

    public YmclGameSessionService(PluginDocumentStore documents) {
        this(documents, System::currentTimeMillis);
    }

    public YmclGameSessionService(PluginDocumentStore documents, LongSupplier clock) {
        this.documents = documents;
        this.clock = clock;
    }

    /** 登记一个刚拉起的游戏进程；profileUuid 必须已校验属于 userId。 */
    public String register(long userId, String profileUuid) {
        String uuid = canonicalUuid(profileUuid);
        if (uuid == null) {
            throw new IllegalArgumentException("profileUuid must be a Minecraft profile UUID");
        }
        prune();
        long mine = sessions.values().stream().filter(entry -> entry.userId == userId).count();
        if (mine >= MAX_PER_USER) {
            sessions.values().stream()
                    .filter(entry -> entry.userId == userId)
                    .min(Comparator.comparingLong(entry -> entry.lastSeen))
                    .ifPresent(oldest -> sessions.remove(oldest.id, oldest));
        }
        String id = randomToken(24);
        sessions.put(id, new Entry(id, userId, uuid, clock.getAsLong()));
        return id;
    }

    /** 续期；会话不存在、已过期或不属于该用户时返回 false（启动器应重新登记）。 */
    public boolean heartbeat(long userId, String sessionId) {
        Entry entry = sessionId == null ? null : sessions.get(sessionId);
        if (entry == null || entry.userId != userId) {
            return false;
        }
        if (expired(entry)) {
            sessions.remove(entry.id, entry);
            return false;
        }
        entry.lastSeen = clock.getAsLong();
        return true;
    }

    /** 进程退出：立即结束；未知会话视为已结束。 */
    public void end(long userId, String sessionId) {
        Entry entry = sessionId == null ? null : sessions.get(sessionId);
        if (entry != null && entry.userId == userId) {
            sessions.remove(entry.id, entry);
        }
    }

    /** 此刻是否有该角色的存活游戏会话。 */
    public boolean active(String profileUuid) {
        String uuid = canonicalUuid(profileUuid);
        if (uuid == null) {
            return false;
        }
        return sessions.values().stream().anyMatch(entry -> entry.profileUuid.equals(uuid) && !expired(entry));
    }

    int size() {
        return sessions.size();
    }

    private boolean expired(Entry entry) {
        return clock.getAsLong() - entry.lastSeen >= TTL_SECONDS * 1000;
    }

    private void prune() {
        sessions.values().removeIf(this::expired);
    }

    // ── YGLogin 查询令牌（只存摘要；明文仅在轮换时返回一次）────────────────

    public synchronized String rotateBridgeToken() {
        String token = randomToken(32);
        documents.save(TOKEN_COLLECTION, TOKEN_DOC, Map.of("digest", sha256(token), "updatedAt", clock.getAsLong()));
        return token;
    }

    public boolean bridgeTokenValid(String supplied) {
        if (supplied == null || supplied.isBlank()) {
            return false;
        }
        String stored = documents.findById(TOKEN_COLLECTION, TOKEN_DOC)
                .map(doc -> doc.get("digest") == null ? "" : String.valueOf(doc.get("digest")))
                .orElse("");
        if (stored.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(stored.getBytes(StandardCharsets.UTF_8),
                sha256(supplied.strip()).getBytes(StandardCharsets.UTF_8));
    }

    public static String canonicalUuid(String value) {
        if (value == null) {
            return null;
        }
        String plain = value.strip().replace("-", "").toLowerCase(Locale.ROOT);
        return plain.matches("[0-9a-f]{32}") ? plain : null;
    }

    private static String randomToken(int bytes) {
        byte[] raw = new byte[bytes];
        RANDOM.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
