package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.qqrobot.domain.BindSettings;
import online.yudream.plugin.qqrobot.domain.BindingRecord;

import java.time.Instant;
import java.time.Clock;
import java.time.Duration;
import java.util.Comparator;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.base.plugin.spi.system.user.PluginUserService;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class BindingService {
    private static final String COLLECTION = "qqrobot-binding";
    private static final String REVOKED_PROFILES = "qqrobot-revoked-profiles";
    public static final String UNBOUND_ID = "未绑定ID";
    /** 群里认不出发言人对应的官网账号时的统一提示。 */
    public static final String NOT_RECOGNIZED = "还没认出你的官网账号，请过几秒再 @我 发一次。"
            + "还是不行的话，请用 QQ 登录官网，在个人中心复制 6 位验证码，再回群里 @我 发送。";

    private final PluginDocumentStore documents;
    private final SettingsService settings;

    private static final String UNLINKS = "qqrobot-alt-unlinks";
    /** 小号解绑冷却天数，沿用旧官网后台的设置。 */
    private static final int ALT_UNLINK_COOLDOWN_DAYS = 60;
    private final PluginUserService users;
    private final Clock clock;

    public BindingService(PluginDocumentStore documents, SettingsService settings) {
        this(documents, settings, null, Clock.systemUTC());
    }

    public BindingService(PluginDocumentStore documents, SettingsService settings, PluginUserService users, Clock clock) {
        this.users = users;
        this.clock = clock;
        this.documents = documents;
        this.settings = settings;
    }

    public BindingRecord bind(String socialId, String socialName, String playerName, String serverId) {
        return bind(socialId, socialName, playerName, serverId, "", "");
    }

	private java.util.function.Consumer<BindingRecord> onUnbound = record -> {};

	public void onUnbound(java.util.function.Consumer<BindingRecord> listener) {
		onUnbound = listener;
	}

	public record BindOutcome(BindingRecord record, boolean created) {}

	public BindingRecord bind(String socialId, String socialName, String playerName, String serverId,
			String groupId, String connectionId) {
		return bindWithResult(socialId, socialName, playerName, serverId, groupId, connectionId, "").record();
	}

	public synchronized BindOutcome bindWithResult(String socialId, String socialName, String playerName, String serverId,
			String groupId, String connectionId, String protocol) {
        return bindWithResult(socialId, socialName, playerName, serverId, groupId, connectionId, protocol, "");
    }

    public synchronized BindOutcome bindWithResult(String socialId, String socialName, String playerName, String serverId,
            String groupId, String connectionId, String protocol, String playerUuid) {
        if (socialId == null || socialId.isBlank()) {
            throw QqRobotException.badRequest("社交账号不能为空");
        }
        socialId = socialId.trim();
        BindSettings current = settings.bindSettings();
        playerName = normalizePlayer(playerName, current.restrictChineseNames());
        PluginMessagingIdentity identity = messagingIdentity(socialId, protocol, connectionId, groupId);
        Long owner = verifiedOwner(identity);
        for (int pageNumber = 1; ; pageNumber++) {
            List<BindingRecord> batch = page(pageNumber, 100);
            for (BindingRecord existing : batch) {
				boolean sameUuid = !playerUuid.isBlank() && playerUuid.equals(existing.playerUuid());
				if (!sameUuid && !existing.playerName().equalsIgnoreCase(playerName)) continue;
				if (!existing.ownedBy(socialId, protocol, connectionId, groupId)) {
					throw QqRobotException.conflict("该游戏账号已有其他绑定，请先解除原绑定");
				}
                if (!playerUuid.isBlank() && existing.playerUuid().isBlank()) {
                    BindingRecord upgraded = new BindingRecord(existing.id(), existing.socialId(), existing.socialName(),
                            playerName, existing.serverId(), existing.groupId(), existing.connectionId(),
                            existing.boundAt(), existing.protocol(), playerUuid);
                    documents.save(COLLECTION, upgraded.id(), upgraded.toDocument());
                    return new BindOutcome(upgraded, false);
                }
				if (!playerUuid.isBlank() && !sameUuid) {
					throw QqRobotException.conflict("同名角色与已绑定的游戏身份不一致");
				}
				if (sameUuid && !existing.playerName().equals(playerName)) {
					BindingRecord renamed = new BindingRecord(existing.id(), existing.socialId(), existing.socialName(),
							playerName, existing.serverId(), existing.groupId(), existing.connectionId(),
							existing.boundAt(), existing.protocol(), playerUuid);
					documents.save(COLLECTION, renamed.id(), renamed.toDocument());
					return new BindOutcome(renamed, false);
				}
				clearRestored(owner, playerUuid);
                return new BindOutcome(existing, false);
            }
            if (batch.size() < 100) break;
        }
        // 与官网开通共用的进程内锁：两边同时新增时后到的能看到先到的
        synchronized (gameIdLock(owner, socialId)) {
        var used = gameIds(owner, owned(socialId, protocol, connectionId, groupId));
        String incoming = playerUuid.isBlank() ? "name:" + playerName.toLowerCase(java.util.Locale.ROOT) : playerUuid;
        if (!used.containsKey(incoming) && used.size() >= current.accountsPerSocial()) {
            throw QqRobotException.conflict("每个官网账号 / QQ 最多 " + current.accountsPerSocial() + " 个游戏 ID（主号包含在内），名额已用完");
        }
        String id = BindingRecord.key(socialId, playerName);
        if (documents.findById(COLLECTION, id).isPresent()) id = java.util.UUID.randomUUID().toString();
        BindingRecord record = new BindingRecord(id, socialId,
                socialName == null ? "" : socialName, playerName, serverId == null ? "" : serverId,
				groupId == null ? "" : groupId, connectionId == null ? "" : connectionId, clock.instant(),
				protocol == null ? "" : protocol, playerUuid);
        documents.save(COLLECTION, record.id(), record.toDocument());
        clearRestored(owner, playerUuid);
        return new BindOutcome(record, true);
        }
    }

    private static Object gameIdLock(Long owner, String socialId) {
        return ("yg-game-ids:" + (owner == null ? "qq:" + socialId : owner)).intern();
    }

    private volatile java.util.function.Function<Long, Map<String, String>> websiteRoles = owner -> Map.of();

    /** 官网账号占用名额的游戏角色（UUID → 角色名）；读取失败须抛异常。 */
    public void websiteRoles(java.util.function.Function<Long, Map<String, String>> lookup) {
        this.websiteRoles = lookup;
    }

    /** 已占用的游戏 ID：官网角色与绑定记录合并去重。没有 UUID 的旧记录按角色名对应。 */
    private Map<String, String> gameIds(Long owner, List<BindingRecord> own) {
        Map<String, String> used = new java.util.LinkedHashMap<>();
        if (owner != null) websiteRoles.apply(owner).forEach((uuid, name) -> used.put(canonicalUuid(uuid), name));
        for (var record : owner == null ? own : siteRecords(owner)) {
            if (!record.playerUuid().isBlank()) used.putIfAbsent(record.playerUuid(), record.playerName());
            else if (used.values().stream().noneMatch(name -> name.equalsIgnoreCase(record.playerName())))
                used.put("name:" + record.playerName().toLowerCase(java.util.Locale.ROOT), record.playerName());
        }
        return used;
    }

    /** 一个属于发言人自己的游戏角色；uuid 为空表示没核对过游戏身份的旧绑定。 */
    public record OwnRole(String name, String uuid) {}

    private volatile java.util.function.Function<Long, Map<String, String>> playableRoles = owner -> Map.of();

    /** 官网账号名下现在能进服的游戏角色（UUID → 角色名，主号在前）；读取失败须抛异常。 */
    public void playableRoles(java.util.function.Function<Long, Map<String, String>> lookup) {
        this.playableRoles = lookup;
    }

    /** 自己的游戏角色：官网账号名下的（主号在前），再加上单独绑定过的；owner 为空时只看绑定。 */
    public List<OwnRole> ownRoles(Long owner, List<BindingRecord> own) {
        Map<String, OwnRole> roles = new java.util.LinkedHashMap<>();
        if (owner != null) playableRoles.apply(owner).forEach((uuid, name) ->
                roles.putIfAbsent(name.toLowerCase(java.util.Locale.ROOT), new OwnRole(name, uuid)));
        for (var record : own) {
            if (record.playerName() == null || record.playerName().isBlank()) continue;
            roles.putIfAbsent(record.playerName().toLowerCase(java.util.Locale.ROOT), new OwnRole(record.playerName(), record.playerUuid()));
        }
        return List.copyOf(roles.values());
    }

    /** 该官网账号的绑定记录（UUID 或 name:角色名 → 角色名），供官网开通时一并计入名额。 */
    public Map<String, String> boundRoles(Long owner) {
        Map<String, String> result = new java.util.LinkedHashMap<>();
        for (var record : siteRecords(owner)) {
            result.put(record.playerUuid().isBlank() ? "name:" + record.playerName().toLowerCase(java.util.Locale.ROOT)
                    : record.playerUuid(), record.playerName());
        }
        return result;
    }

    public static String normalizePlayer(String playerName, boolean forbidChinese) {
        String player = playerName == null ? "" : playerName.trim();
        if (!player.matches("[\\p{L}\\p{N}_]{1,16}")) {
            throw QqRobotException.badRequest("游戏 ID 需为 1–16 位字母、数字或下划线");
        }
        if (forbidChinese && player.codePoints().anyMatch(codePoint ->
                Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN)) {
            throw QqRobotException.badRequest("不允许绑定中文玩家名");
        }
        return player;
    }

    public record LegacyPlayer(String name, String uuid) {}

    public synchronized Map<String, Integer> migrateEasyBot(String mode, String batch, String qq, List<LegacyPlayer> players) {
        if (!List.of("plan", "apply", "rollback").contains(mode) || !batch.matches("[a-f0-9]{64}")
                || !qq.matches("[1-9][0-9]{4,19}") || players.isEmpty() || players.size() > 20) {
            throw QqRobotException.badRequest("无效的迁移参数");
        }
        var pending = new java.util.ArrayList<BindingRecord>();
        var matches = new java.util.ArrayList<BindingRecord>();
        var names = new java.util.HashSet<String>();
        var uuids = new java.util.HashSet<String>();
        for (LegacyPlayer player : players) {
            String name = normalizePlayer(player.name(), false);
            String uuid = canonicalUuid(player.uuid());
            if (uuid.isEmpty() || !uuids.add(uuid) || !names.add(name.toLowerCase(java.util.Locale.ROOT))) {
                throw QqRobotException.badRequest("角色名称或 UUID 异常");
            }
            String id = "easybot:" + batch + ":" + uuid;
            var candidate = new BindingRecord(id, qq, "", name, "", "", "", clock.instant(), "milky", uuid);
            var byUuid = findByPlayerUuid(uuid);
            var byName = findByPlayer(name);
            if (byName.isPresent() || byUuid.isPresent()) {
                if (!byName.equals(byUuid) || byName.isEmpty()) return Map.of("conflict", players.size());
                var existing = byName.get();
                if (!existing.ownedBy(qq, "milky", "", "") || !existing.playerName().equals(name))
                    return Map.of("conflict", players.size());
                if (existing.id().equals(id) && existing.protocol().equals("milky")
                        && existing.serverId().isEmpty() && existing.connectionId().isEmpty() && existing.groupId().isEmpty())
                    matches.add(existing);
            } else if (!mode.equals("rollback")) {
                if (documents.findById(REVOKED_PROFILES, uuid).isPresent() || documents.findById(COLLECTION, id).isPresent())
                    return Map.of("conflict", players.size());
                pending.add(candidate);
            }
        }
        if (mode.equals("rollback")) {
            for (var record : matches) {
                documents.delete(COLLECTION, record.id());
                onUnbound.accept(record);
            }
            return Map.of("removed", matches.size(), "skipped", players.size() - matches.size());
        }
        var owner = verifiedOwner(messagingIdentity(qq, "milky", "", ""));
        var used = gameIds(owner, owned(qq, "milky", "", ""));
        pending.forEach(record -> used.put(record.playerUuid(), record.playerName()));
        if (!pending.isEmpty() && used.size() > settings.bindSettings().accountsPerSocial())
            return Map.of("overLimit", players.size());
        if (mode.equals("apply")) {
            for (var record : pending) documents.save(COLLECTION, record.id(), record.toDocument());
        }
        return Map.of(mode.equals("plan") ? "ready" : "created", pending.size(), "existing", players.size() - pending.size());
    }

    public static String canonicalUuid(String value) {
        if (value == null) return "";
        String uuid = value.replace("-", "");
        if (!uuid.matches("(?i)[0-9a-f]{32}")) return "";
        return (uuid.substring(0, 8) + "-" + uuid.substring(8, 12) + "-" + uuid.substring(12, 16)
                + "-" + uuid.substring(16, 20) + "-" + uuid.substring(20)).toLowerCase(java.util.Locale.ROOT);
    }

    public synchronized Optional<BindingRecord> linkInitialProfile(
            online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity identity,
            String name, String uuid, String serverId) {
        if (documents.findById(REVOKED_PROFILES, uuid).isPresent()) return Optional.empty();
        return Optional.of(bindWithResult(identity.identity(), "", name, serverId, identity.groupOpenid(),
                identity.connectionId(), identity.protocol(), uuid).record());
    }

	public synchronized boolean unbind(String socialId, String playerName) {
		Optional<BindingRecord> record = find(socialId, playerName);
		// 管理员删除绑定同样是解绑：若是官网小号，先停用其游戏登录（主号映射不受影响）。
		record.filter(row -> !row.playerUuid().isBlank()).ifPresent(row -> altRevoker.accept(null, row.playerUuid()));
		record.ifPresent(this::delete);
		return record.isPresent();
	}

	public synchronized Optional<BindingRecord> unbindOwned(String socialId, String protocol,
			String connectionId, String groupId, String playerName) {
		var record = owned(socialId, protocol, connectionId, groupId).stream()
                .filter(row -> row.playerName().equalsIgnoreCase(playerName)).findFirst();
        if (record.isEmpty()) return record;
        if (users != null) {
            var owner = verifiedOwner(messagingIdentity(socialId, protocol, connectionId, groupId));
            if (owner == null) throw QqRobotException.conflict("请先在官网验证消息身份，再管理小号");
            unlinkAlt(owner, record.get());
        } else {
            delete(record.get());
        }
        return record;
    }

    private static PluginMessagingIdentity messagingIdentity(String id, String protocol, String connection, String group) {
        return new PluginMessagingIdentity(protocol, "milky".equals(protocol) ? "qq" : "member_openid", id, null, group, connection);
    }

    /** 消息身份对应的官网账号；未对应时为空。 */
    public Optional<Long> siteOwner(PluginMessagingIdentity identity) {
        return Optional.ofNullable(verifiedOwner(identity));
    }

    private Long verifiedOwner(PluginMessagingIdentity identity) {
        return siteOwner(users, identity).orElse(null);
    }

    public static Optional<Long> siteOwner(PluginUserService users, PluginMessagingIdentity identity) {
        if (users == null || !WebsiteGameBinding.usable(identity)) return Optional.empty();
        return users.findByMessagingIdentity(identity)
                .filter(user -> users.listMessagingIdentities(user.id()).stream()
                        .anyMatch(stored -> WebsiteGameBinding.sameMessagingIdentity(stored, identity)))
                .map(user -> user.id());
    }

    public List<BindingRecord> siteRecords(Long owner) {
        return users.listMessagingIdentities(owner).stream().filter(WebsiteGameBinding::usable)
                .flatMap(identity -> owned(identity.identity(), identity.protocol(), identity.connectionId(), identity.groupOpenid()).stream())
                .distinct().sorted(Comparator.comparing(BindingRecord::boundAt).thenComparing(BindingRecord::id)).toList();
    }

    public boolean allowSelfUnbind() { return settings.bindSettings().allowUnbind(); }

    public List<Map<String, Object>> unlinkHistory(Long owner) {
        var history = new java.util.ArrayList<Map<String, Object>>();
        for (int page = 1; ; page++) {
            var rows = documents.findByField(UNLINKS, "owner", owner.toString(), page, 100);
            history.addAll(rows);
            if (rows.size() < 100) break;
        }
        history.sort(Comparator.comparing(row -> String.valueOf(row.get("expiresAt")), Comparator.reverseOrder()));
        return List.copyOf(history);
    }

    private void clearRestored(Long owner, String uuid) {
        if (owner != null && !uuid.isBlank()) {
            String id = owner + ":" + uuid;
            if (documents.findById(UNLINKS, id).isPresent()) documents.delete(UNLINKS, id);
        }
    }

    private java.util.function.Function<Long,String> primaryLookup = owner -> "";
    /** 解绑小号时停用其游戏登录（registration-provision）；owner 为 null 表示管理员操作。失败即抛出，不继续解绑。 */
    private java.util.function.BiConsumer<Long, String> altRevoker = (owner, uuid) -> { };

    public void altRevoker(java.util.function.BiConsumer<Long, String> revoker) {
        this.altRevoker = revoker == null ? (owner, uuid) -> { } : revoker;
    }

    /** 退群 / 批量清理：主号与小号的游戏登录一并停用（保留角色名与官网账号，可重新开通）。 */
    private java.util.function.BiConsumer<Long, String> gameLoginRevoker = (owner, uuid) -> { };

    public void gameLoginRevoker(java.util.function.BiConsumer<Long, String> revoker) {
        this.gameLoginRevoker = revoker == null ? (owner, uuid) -> { } : revoker;
    }

    public void primaryLookup(java.util.function.Function<Long,String> lookup) {
        this.primaryLookup = lookup;
    }

    public String protectedPrimary(Long owner, List<BindingRecord> records) {
        String primary = primaryLookup.apply(owner);
        if (!primary.isBlank() || records.isEmpty()) return primary;
        return records.getFirst().playerName();
    }

    private void unlinkAlt(Long owner, BindingRecord record) {
        var owned = siteRecords(owner);
        if (owned.isEmpty() || !owned.contains(record)) throw QqRobotException.notFound("找不到这个小号");
        if (record.playerName().equalsIgnoreCase(protectedPrimary(owner, owned))) throw QqRobotException.conflict("主号不能自助解绑");
        if (record.playerUuid().isBlank()) throw QqRobotException.conflict("请先在游戏中验证角色身份");
        Instant now = clock.instant();
        for (var previous : unlinkHistory(owner)) {
            Instant until = Instant.parse(previous.get("expiresAt").toString());
            if (now.isBefore(until) && !record.playerUuid().equals(previous.get("uuid"))) {
                long days = Math.ceilDiv(Duration.between(now, until).toMillis(), 86400000L);
                throw QqRobotException.conflict("解绑冷却中，约剩 " + days + " 天，到期时间 " + until);
            }
        }
        // 解绑小号 = 停用游戏登录：先成功停用（幂等），再写冷却记录、删除绑定；失败时整体不生效。
        altRevoker.accept(owner, record.playerUuid());
        // Persist first. A retry for this exact UUID can finish deletion after an interrupted write.
        String id = owner + ":" + record.playerUuid();
        if (documents.findById(UNLINKS, id).isEmpty()) {
            documents.save(UNLINKS, id, Map.of("id", id, "owner", owner.toString(), "uuid", record.playerUuid(),
                    "player", record.playerName(), "unboundAt", now.toString(), "expiresAt", now.plus(Duration.ofDays(ALT_UNLINK_COOLDOWN_DAYS)).toString()));
        }
        delete(record);
    }

    /**
     * 批量解绑（退群自动解绑与旧版清理）：先停用该记录对应主号 / 小号的游戏登录（锁定密码、关闭免密，保留角色名），
     * 成功后才删除绑定。单条停用失败时保留该条绑定（不留「绑定已删、游戏仍能登录」的半成品），其余照常；
     * 失败条数见 {@link #lastRevokeFailures()}。
     */
    private List<BindingRecord> revokeAndDelete(List<BindingRecord> records) {
        return revokeAndDelete(records, uuid -> gameLoginRevoker.accept(null, uuid));
    }

    private List<BindingRecord> revokeAndDelete(List<BindingRecord> records, java.util.function.Consumer<String> revoker) {
        List<BindingRecord> removed = new java.util.ArrayList<>();
        List<BindingRecord> failed = new java.util.ArrayList<>();
        for (BindingRecord record : records) {
            try {
                if (!record.playerUuid().isBlank()) revoker.accept(record.playerUuid());
            } catch (RuntimeException error) {
                failed.add(record);
                System.getLogger(BindingService.class.getName()).log(System.Logger.Level.WARNING,
                        "Alt game login revoke failed, binding kept: player={0} reason={1}", record.playerName(), error.getMessage());
                continue;
            }
            delete(record);
            removed.add(record);
        }
        lastRevokeFailures = List.copyOf(failed);
        return List.copyOf(removed);
    }

    private volatile List<BindingRecord> lastRevokeFailures = List.of();

    /** 最近一次批量解绑中因游戏登录停用失败而保留的绑定。 */
    public List<BindingRecord> lastRevokeFailures() {
        return lastRevokeFailures;
    }

	private void delete(BindingRecord record) {
        if (!record.playerUuid().isBlank()) {
            documents.save(REVOKED_PROFILES, record.playerUuid(), Map.of("id", record.playerUuid()));
        }
		documents.delete(COLLECTION, record.id());
		onUnbound.accept(record);
	}

	public List<BindingRecord> owned(String socialId, String protocol, String connectionId, String groupId) {
		return allBySocial(socialId).stream()
				.filter(record -> record.ownedBy(socialId, protocol, connectionId, groupId)).toList();
	}

	/** Legacy unscoped cleanup must never delete a known official identity. */
	public synchronized List<BindingRecord> unbindAll(String socialId) {
		List<BindingRecord> records = allBySocial(socialId).stream()
				.filter(record -> !"official".equalsIgnoreCase(record.protocol())).toList();
		return revokeAndDelete(records);
	}

	public synchronized List<BindingRecord> unbindIdentity(String socialId, String protocol,
			String connectionId, String groupId) {
		List<BindingRecord> records = owned(socialId, protocol, connectionId, groupId);
		return revokeAndDelete(records);
	}

    /** 退群清理绑定：由调用方决定每条记录删除前的停用动作，抛异常则保留该条绑定。 */
    public synchronized List<BindingRecord> unbindIdentity(String socialId, String protocol,
            String connectionId, String groupId, java.util.function.Consumer<String> revoker) {
        return revokeAndDelete(owned(socialId, protocol, connectionId, groupId), revoker);
    }

    /** 官方成员 OpenID 属于连接和群，不能清理同值但属于另一身份作用域的记录。 */
    public synchronized List<BindingRecord> unbindInGroup(String socialId, String connectionId, String groupId) {
        if (connectionId == null || connectionId.isBlank() || groupId == null || groupId.isBlank()) {
            return List.of();
        }
        List<BindingRecord> records = allBySocial(socialId).stream()
                .filter(record -> connectionId.equals(record.connectionId()) && groupId.equals(record.groupId()))
                .toList();
        return revokeAndDelete(records);
    }

    /** 先收集再删除，避免删除前页记录后，后页偏移导致漏掉历史绑定。 */
    private List<BindingRecord> allBySocial(String socialId) {
        List<BindingRecord> records = new java.util.ArrayList<>();
        for (int pageNumber = 1; ; pageNumber++) {
            List<BindingRecord> batch = bySocial(socialId, pageNumber, 100);
            records.addAll(batch);
            if (batch.size() < 100) return records;
        }
    }

    public Optional<BindingRecord> find(String socialId, String playerName) {
		return documents.findById(COLLECTION, BindingRecord.key(socialId, playerName))
				.map(BindingRecord::fromDocument)
                .filter(record -> record.playerName().equalsIgnoreCase(playerName))
				.or(() -> allBySocial(socialId).stream()
						.filter(record -> record.playerName().equalsIgnoreCase(playerName)).findFirst());
    }

    public Optional<BindingRecord> findByPlayer(String playerName) {
        for (int pageNumber = 1; ; pageNumber++) {
            List<BindingRecord> records = page(pageNumber, 100);
            Optional<BindingRecord> match = records.stream()
                    .filter(record -> record.playerName().equalsIgnoreCase(playerName))
                    .findFirst();
            if (match.isPresent() || records.size() < 100) {
                return match;
            }
        }
    }

    public Optional<BindingRecord> findByPlayerUuid(String uuid) {
        if (uuid.isBlank()) return Optional.empty();
        return documents.findByField(COLLECTION, "playerUuid", uuid, 1, 2).stream()
                .map(BindingRecord::fromDocument).findFirst();
    }

    public synchronized Optional<BindingRecord> observePlayer(String uuid, String name) {
        var known = findByPlayerUuid(uuid);
        if (known.isEmpty() || known.get().playerName().equals(name) || name == null
                || !name.matches("[\\p{L}\\p{N}_]{1,16}")) return known;
        var record = known.get();
        if (findByPlayer(name).filter(other -> !other.id().equals(record.id())).isPresent()) return known;
        var renamed = new BindingRecord(record.id(), record.socialId(), record.socialName(), name,
                record.serverId(), record.groupId(), record.connectionId(), record.boundAt(), record.protocol(), uuid);
        documents.save(COLLECTION, renamed.id(), renamed.toDocument());
        return Optional.of(renamed);
    }

    public List<BindingRecord> bySocial(String socialId, int page, int size) {
        return documents.findByField(COLLECTION, "socialId", socialId, Math.max(1, page), Math.max(1, Math.min(100, size)))
                .stream().map(BindingRecord::fromDocument).toList();
    }

    public List<BindingRecord> page(int page, int size) {
        return documents.findAll(COLLECTION, Math.max(1, page), Math.max(1, Math.min(100, size)))
                .stream().map(BindingRecord::fromDocument).toList();
    }

    public long count() {
        return documents.count(COLLECTION);
    }

    public record SearchResult(List<BindingRecord> records, long total) {}

    public SearchResult search(String keyword, String server, boolean needsVerification, int page, int size) {
        String needle = keyword.strip().toLowerCase(java.util.Locale.ROOT);
        if (needle.isEmpty() && server.isBlank() && !needsVerification) {
            return new SearchResult(page(page, size), count());
        }
        int safeSize = Math.max(1, Math.min(100, size));
        long skip = (long) (Math.max(1, page) - 1) * safeSize;
        long total = 0;
        List<BindingRecord> records = new java.util.ArrayList<>();
        for (int batch = 1; ; batch++) {
            List<BindingRecord> entries = page(batch, 100);
            for (BindingRecord record : entries) {
                if (needsVerification && !record.playerUuid().isBlank()) continue;
                if (!server.isBlank() && !server.equals(record.serverId())) continue;
                if (!needle.isEmpty() && java.util.stream.Stream.of(record.socialId(), record.socialName(),
                        record.playerName(), record.playerUuid()).noneMatch(value ->
                        value != null && value.toLowerCase(java.util.Locale.ROOT).contains(needle))) continue;
                if (total >= skip && records.size() < safeSize) records.add(record);
                total++;
            }
            if (entries.size() < 100) return new SearchResult(List.copyOf(records), total);
        }
    }

    public long countBySocial(String socialId) {
        return documents.findByField(COLLECTION, "socialId", socialId, 1, 200).size();
    }

    public String describe(String socialId) {
        List<BindingRecord> records = bySocial(socialId, 1, 50);
        if (records.isEmpty()) {
            return UNBOUND_ID;
        }
        return records.stream().map(BindingRecord::playerName).reduce((left, right) -> left + "、" + right).orElse("");
    }

}
