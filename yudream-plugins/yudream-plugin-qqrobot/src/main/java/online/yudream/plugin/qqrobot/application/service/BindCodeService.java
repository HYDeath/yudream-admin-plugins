package online.yudream.plugin.qqrobot.application.service;

import online.yudream.plugin.qqrobot.domain.BindSettings;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** 一次性双向绑定码；进程重启后失效，不把游戏验证码当作账号登录凭据。 */
public class BindCodeService {
    private static final String NUMERIC = "0123456789";
    private static final String ALNUM = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final Map<String, PendingCode> pending = new HashMap<>();
    private final Map<CodeScope, PendingCode> latest = new HashMap<>();

    public BindCodeService() {
        this(Clock.systemUTC());
    }

    private java.util.function.Predicate<String> reserved = code -> false;

    /** 官网验证码是 6 位数字，游戏码也可能设成 6 位，生成时避开正在使用的。 */
    public void attachReserved(java.util.function.Predicate<String> reserved) {
        this.reserved = reserved;
    }

    BindCodeService(Clock clock) {
        this.clock = clock;
    }

    private record CodeScope(String player, String server, String social) {}

    public record PendingCode(String code, String playerName, String serverId, String socialId,
                              String socialName, String groupId, String connectionId,
                              Instant expiresAt, BindSettings settings, String protocol, String playerUuid) {
        public PendingCode(String code, String playerName, String serverId, String socialId,
                String socialName, String groupId, String connectionId, Instant expiresAt, BindSettings settings,
                String protocol) {
            this(code, playerName, serverId, socialId, socialName, groupId, connectionId, expiresAt, settings, protocol, "");
        }
		public PendingCode(String code, String playerName, String serverId, String socialId,
				String socialName, String groupId, String connectionId, Instant expiresAt, BindSettings settings) {
			this(code, playerName, serverId, socialId, socialName, groupId, connectionId, expiresAt, settings, "");
		}
        public PendingCode(String code, String playerName, String serverId, String socialId,
                           String socialName, Instant expiresAt, BindSettings settings) {
            this(code, playerName, serverId, socialId, socialName, "", "", expiresAt, settings);
        }
    }

    public synchronized PendingCode issue(String playerName, String serverId, String socialId, String socialName,
                                          BindSettings settings) {
        return issue(playerName, serverId, socialId, socialName, "", "", settings);
    }

    public synchronized PendingCode issue(String playerName, String serverId, String socialId, String socialName,
                                          String groupId, String connectionId, BindSettings settings) {
		return issue(playerName, serverId, socialId, socialName, groupId, connectionId, settings, "");
	}

	public synchronized PendingCode issue(String playerName, String serverId, String socialId, String socialName,
			String groupId, String connectionId, BindSettings settings, String protocol) {
        return issue(playerName, serverId, socialId, socialName, groupId, connectionId, settings, protocol, "");
    }

    public synchronized PendingCode forAdmission(String player, String uuid, String server, BindSettings settings) {
        purgeExpired();
        var previous = latest.get(new CodeScope(player.toLowerCase(Locale.ROOT), server, ""));
        if (previous != null && uuid.equals(previous.playerUuid()) && pending.containsKey(previous.code())) {
            return previous;
        }
        return issue(player, server, "", "", "", "", settings, "", uuid);
    }

    private PendingCode issue(String playerName, String serverId, String socialId, String socialName,
            String groupId, String connectionId, BindSettings settings, String protocol, String playerUuid) {
        purgeExpired();
        String player = BindingService.normalizePlayer(playerName, settings.restrictChineseNames());
        String server = text(serverId);
        String social = text(socialId);
        if (server.isBlank() && social.isBlank()) {
            throw QqRobotException.badRequest("绑定码必须由游戏服务器或消息身份发起");
        }
        BindSettings normalized = settings.normalized();
        String code = generate(normalized);
        PendingCode value = new PendingCode(code, player, server, social, text(socialName),
                text(groupId), text(connectionId), clock.instant().plus(Duration.ofMinutes(normalized.codeTtlMinutes())),
                normalized, text(protocol), playerUuid);
        PendingCode previous = latest.put(scope(value), value);
        if (previous != null) pending.remove(previous.code(), previous);
        pending.put(code, value);
        return value;
    }

    public synchronized Optional<PendingCode> take(String code) {
        purgeExpired();
        return Optional.ofNullable(pending.remove(normalizeCode(code)));
    }

    public synchronized Optional<PendingCode> peek(String code) {
        purgeExpired();
        return Optional.ofNullable(pending.get(normalizeCode(code)));
    }

    /** 业务拒绝后只恢复仍为本次签发的码，不能复活已被重新签发替换的旧码。 */
    public synchronized void restore(PendingCode value) {
        purgeExpired();
        if (value != null && value.expiresAt().isAfter(clock.instant())
                && value.equals(latest.get(scope(value)))) {
            pending.putIfAbsent(value.code(), value);
        }
    }

    /** 群里签发的码只能由对应玩家在可信游戏连接中确认。 */
    public synchronized Optional<PendingCode> takeForPlayer(String code, String player, String serverId) {
        Optional<PendingCode> found = peek(code);
        if (found.isEmpty() || found.get().socialId().isBlank()
                || !found.get().playerName().equalsIgnoreCase(text(player))
                || (!found.get().serverId().isBlank() && !found.get().serverId().equals(serverId))) {
            return Optional.empty();
        }
        return take(code);
    }

    /** 游戏签发且尚未指定 QQ 的码，才允许从消息端兑换。 */
    public synchronized Optional<PendingCode> takeFromServer(String code) {
        Optional<PendingCode> found = peek(code);
        if (found.isEmpty() || found.get().serverId().isBlank() || !found.get().socialId().isBlank()) {
            return Optional.empty();
        }
        return take(code);
    }

	/** A completed bind or unlink revokes every outstanding challenge for this player. */
	public synchronized void cancelPlayer(String player) {
		pending.entrySet().removeIf(entry -> entry.getValue().playerName().equalsIgnoreCase(player));
		latest.entrySet().removeIf(entry -> entry.getValue().playerName().equalsIgnoreCase(player));
	}

    public synchronized int pendingCount() {
        purgeExpired();
        return pending.size();
    }

    private void purgeExpired() {
        Instant now = clock.instant();
        pending.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
        latest.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
    }

    private static CodeScope scope(PendingCode value) {
        return new CodeScope(value.playerName().toLowerCase(Locale.ROOT), value.serverId(),
				value.socialId().isBlank() ? "" : value.protocol() + ":" + value.socialId() + ":" + value.connectionId() + ":" + value.groupId());
    }

    private static String normalizeCode(String code) {
        return text(code).toUpperCase(Locale.ROOT);
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    private String generate(BindSettings settings) {
        String alphabet = "alnum".equals(settings.codeCharset()) ? ALNUM : NUMERIC;
        for (int attempt = 0; attempt < 64; attempt++) {
            StringBuilder builder = new StringBuilder(settings.codeLength());
            for (int index = 0; index < settings.codeLength(); index++) {
                builder.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
			// Six decimal digits belong to the host's site-identity challenge namespace.
			String generated = builder.toString();
			String code = generated.matches("\\d{6}") ? "G" + generated : generated;
            if (!reserved.test(code) && !pending.containsKey(code) && latest.values().stream().noneMatch(value -> value.code().equals(code))) {
                return code;
            }
        }
        throw new IllegalStateException("绑定码生成失败，请重试");
    }
}
