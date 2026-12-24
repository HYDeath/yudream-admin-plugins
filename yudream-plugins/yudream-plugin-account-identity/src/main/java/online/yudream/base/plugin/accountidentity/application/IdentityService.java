package online.yudream.base.plugin.accountidentity.application;

import online.yudream.base.plugin.accountidentity.api.AccountIdentityApi;
import online.yudream.base.plugin.accountidentity.infrastructure.IdentityRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public final class IdentityService implements AccountIdentityApi {
    private static final long DEFAULT_CLAIM_SECONDS = 600;
    private static final long MAX_CLAIM_SECONDS = 1800;
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final String ACTIVE = "ACTIVE";
    private static final String PENDING = "PENDING";
    private static final String PROCESSING = "PROCESSING";
    private static final String USED = "USED";

    private final IdentityRepository repository;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public IdentityService(IdentityRepository repository) {
        this(repository, Clock.systemUTC());
    }

    public IdentityService(IdentityRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Override
    public synchronized Optional<String> findUserId(String type, String provider, String externalId) {
        return repository.findLink(identityId(type, provider, externalId))
                .filter(document -> ACTIVE.equals(String.valueOf(document.getOrDefault("status", ACTIVE))))
                .map(document -> String.valueOf(document.get("userId")));
    }

    @Override
    public synchronized List<IdentityLink> list(String userId) {
        return repository.findLinksByUser(required(userId, "userId")).stream()
                .map(IdentityService::toLink)
                .toList();
    }

    @Override
    public synchronized IdentityLink link(String userId, String type, String provider, String externalId,
                                           String label, String source) {
        String owner = required(userId, "userId");
        String normalizedType = normalizePart(type, "type");
        String normalizedProvider = normalizePart(provider, "provider");
        String normalizedExternal = normalizeExternal(normalizedType, normalizedProvider, externalId);
        String id = identityId(normalizedType, normalizedProvider, normalizedExternal);
        Optional<Map<String, Object>> existing = repository.findLink(id);
        if (existing.isPresent()) {
            Map<String, Object> document = existing.get();
            if (!ACTIVE.equals(String.valueOf(document.getOrDefault("status", ACTIVE)))) {
                throw new IllegalStateException("身份关联已撤销，不能重新绑定");
            }
            String existingUser = required(String.valueOf(document.get("userId")), "link.userId");
            if (!owner.equals(existingUser)) {
                throw new IllegalStateException("该身份已经绑定其他站点用户");
            }
            return toLink(document);
        }
        long now = now();
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("id", id);
        document.put("userId", owner);
        document.put("type", normalizedType);
        document.put("provider", normalizedProvider);
        document.put("externalId", normalizedExternal);
        document.put("label", clean(label, 120));
        document.put("source", clean(source, 80));
        document.put("status", ACTIVE);
        document.put("createdAt", now);
        repository.saveLink(id, document);
        return toLink(document);
    }

    @Override
    public synchronized Claim issueClaim(String userId, long ttlSeconds) {
        String owner = required(userId, "userId");
        long ttl = ttlSeconds <= 0 ? DEFAULT_CLAIM_SECONDS : Math.min(MAX_CLAIM_SECONDS, Math.max(60, ttlSeconds));
        long createdAt = now();
        long expiresAt = createdAt + ttl * 1000L;
        String code;
        String hash;
        do {
            code = randomCode(8);
            hash = digest(code);
        } while (repository.findClaim(hash).isPresent());
        repository.saveClaim(hash, Map.of(
                "id", hash,
                "userId", owner,
                "expiresAt", expiresAt,
                "createdAt", createdAt,
                "status", PENDING,
                "consumed", 0L
        ));
        return new Claim(code, owner, expiresAt);
    }

    @Override
    public synchronized IdentityLink consumeClaim(String code, String type, String provider, String externalId,
                                                   String label, String source) {
        return consumeClaim(code, type, provider, externalId, label, source, null);
    }

    /**
     * Consumes a bridge claim for one canonical identity. The optional expected
     * owner is checked before reserving the claim or writing an identity link.
     */
    public synchronized IdentityLink consumeClaim(String code, String type, String provider, String externalId,
                                                   String label, String source, String expectedUserId) {
        String raw = required(code, "code");
        String claimId = digest(raw);
        Map<String, Object> claim = repository.findClaim(claimId)
                .orElseThrow(() -> new IllegalArgumentException("认领码不存在或已过期"));
        String owner = required(String.valueOf(claim.get("userId")), "claim.userId");
        String expected = optional(expectedUserId);
        if (expected != null && !owner.equals(expected)) {
            throw new IllegalArgumentException("认领码不属于指定用户");
        }

        String normalizedType = normalizePart(type, "type");
        String normalizedProvider = normalizePart(provider, "provider");
        String normalizedExternal = normalizeExternal(normalizedType, normalizedProvider, externalId);
        String targetId = identityId(normalizedType, normalizedProvider, normalizedExternal);
        long currentTime = now();

        for (int attempt = 0; attempt < 3; attempt++) {
            String status = String.valueOf(claim.getOrDefault("status", PENDING));
            String boundIdentity = optional(claim.get("identityId"));
            if (boundIdentity != null && !targetId.equals(boundIdentity)) {
                throw new IllegalArgumentException("认领码已经绑定其他身份");
            }
            if (USED.equals(status)) {
                return replayClaim(claim, owner, targetId);
            }
            long expiresAt = number(claim.get("expiresAt"));
            if (expiresAt <= currentTime || (!PENDING.equals(status) && !PROCESSING.equals(status))) {
                throw new IllegalArgumentException("认领码不存在或已过期");
            }
            if (PENDING.equals(status)) {
                ensureLinkAvailable(owner, targetId);
                Map<String, Object> reserved = new LinkedHashMap<>(claim);
                reserved.put("status", PROCESSING);
                reserved.put("consumed", 1L);
                reserved.put("identityId", targetId);
                reserved.put("processingAt", currentTime);

                boolean reservedByCas = repository.reserveClaim(claimId, reserved);
                Map<String, Object> refreshed = repository.findClaim(claimId).orElse(null);
                if (reservedByCas) {
                    claim = refreshed == null ? reserved : refreshed;
                    continue;
                }
                // The SPI default is an unsupported CAS operation. Only take
                // this fallback while the re-read still proves the claim is
                // pending; a changed document belongs to another consumer.
                if (refreshed != null
                        && PENDING.equals(String.valueOf(refreshed.getOrDefault("status", PENDING)))
                        && number(refreshed.getOrDefault("consumed", 0L)) <= 0) {
                    repository.saveClaim(claimId, reserved);
                    claim = reserved;
                    continue;
                }
                if (refreshed == null) {
                    throw new IllegalArgumentException("认领码不存在或已过期");
                }
                claim = refreshed;
                continue;
            }

            // PROCESSING is recoverable: the first request may have linked the
            // identity and failed before recording USED. A same-identity retry
            // can safely finish that operation; a different identity was
            // rejected above.
            IdentityLink link = link(owner, normalizedType, normalizedProvider, normalizedExternal,
                    label, source == null || source.isBlank() ? "claim" : source);
            Map<String, Object> used = new LinkedHashMap<>(claim);
            used.put("status", USED);
            used.put("consumed", 1L);
            used.put("usedAt", currentTime);
            used.put("identityId", link.id());
            repository.saveClaim(claimId, used);
            return link;
        }
        throw new IllegalStateException("认领码并发消费失败，请稍后重试");
    }

    /** 正版 Minecraft 身份（官方 UUID 由 yudream-skin 经官方链路验证）。 */
    public static final String OFFICIAL_TYPE = "official-minecraft";
    public static final String OFFICIAL_PROVIDER = "mojang";
    private static final String RELEASED = "RELEASED";

    /** 官方 UUID 仍被其他站点用户的生效身份占用时返回原因（只读）。 */
    public synchronized Optional<String> officialConflict(String userId, String officialUuid) {
        String owner = required(userId, "userId");
        return repository.findLink(identityId(OFFICIAL_TYPE, OFFICIAL_PROVIDER, officialExternal(officialUuid)))
                .filter(document -> ACTIVE.equals(String.valueOf(document.getOrDefault("status", ACTIVE))))
                .filter(document -> !owner.equals(String.valueOf(document.get("userId"))))
                .map(document -> "该正版 UUID 的身份关联属于其他站点用户，请联系管理员");
    }

    /**
     * 写入或更新正版身份：externalId = 官方 UUID（不变），label = 当前官方角色名（随改名更新）。
     * 管理员撤销（REVOKED）的身份不会被自动恢复；解绑释放（RELEASED）后可重新关联。
     */
    @Override
    public synchronized IdentityLink upsertOfficial(String userId, String officialUuid, String name, String source) {
        String owner = required(userId, "userId");
        String external = officialExternal(officialUuid);
        String id = identityId(OFFICIAL_TYPE, OFFICIAL_PROVIDER, external);
        Optional<Map<String, Object>> existing = repository.findLink(id);
        long now = now();
        Map<String, Object> document = new LinkedHashMap<>();
        if (existing.isPresent()) {
            Map<String, Object> current = existing.get();
            String status = String.valueOf(current.getOrDefault("status", ACTIVE));
            if (!ACTIVE.equals(status) && !RELEASED.equals(status)) {
                throw new IllegalStateException("该正版身份关联已被管理员撤销，不能自动恢复");
            }
            if (ACTIVE.equals(status) && !owner.equals(String.valueOf(current.get("userId")))) {
                throw new IllegalStateException("该身份已经绑定其他站点用户");
            }
            if (ACTIVE.equals(status) && owner.equals(String.valueOf(current.get("userId")))
                    && clean(name, 120).equals(String.valueOf(current.getOrDefault("label", "")))) {
                return toLink(current);
            }
            document.putAll(current);
        } else {
            document.put("createdAt", now);
        }
        document.put("id", id);
        document.put("userId", owner);
        document.put("type", OFFICIAL_TYPE);
        document.put("provider", OFFICIAL_PROVIDER);
        document.put("externalId", external);
        document.put("label", clean(name, 120));
        document.put("source", clean(source, 80));
        document.put("status", ACTIVE);
        document.put("updatedAt", now);
        document.remove("releasedAt");
        repository.saveLink(id, document);
        return toLink(document);
    }

    /** 正版绑定解除：身份标记为 RELEASED（不再解析到站点用户）。 */
    @Override
    public synchronized void releaseOfficial(String userId, String officialUuid) {
        String id = identityId(OFFICIAL_TYPE, OFFICIAL_PROVIDER, officialExternal(officialUuid));
        repository.findLink(id)
                .filter(document -> ACTIVE.equals(String.valueOf(document.getOrDefault("status", ACTIVE))))
                .filter(document -> userId == null || userId.equals(String.valueOf(document.get("userId"))))
                .ifPresent(document -> {
                    Map<String, Object> released = new LinkedHashMap<>(document);
                    released.put("status", RELEASED);
                    released.put("releasedAt", now());
                    repository.saveLink(id, released);
                });
    }

    @Override
    public synchronized void renameOfficial(String userId, String officialUuid, String name) {
        String owner = required(userId, "userId");
        String label = required(clean(name, 120), "name");
        String id = identityId(OFFICIAL_TYPE, OFFICIAL_PROVIDER, officialExternal(officialUuid));
        repository.findLink(id)
                .filter(document -> ACTIVE.equals(String.valueOf(document.getOrDefault("status", ACTIVE))))
                .filter(document -> owner.equals(String.valueOf(document.get("userId"))))
                .filter(document -> !label.equals(document.get("label")))
                .ifPresent(document -> {
                    Map<String, Object> renamed = new LinkedHashMap<>(document);
                    renamed.put("label", label);
                    renamed.put("updatedAt", now());
                    repository.saveLink(id, renamed);
                });
    }

    /** YGLogin 桥：按官方 UUID（premiumId）解析生效的正版身份。 */
    public synchronized Optional<IdentityLink> resolveOfficial(String officialUuid) {
        return repository.findLink(identityId(OFFICIAL_TYPE, OFFICIAL_PROVIDER, officialExternal(officialUuid)))
                .filter(document -> ACTIVE.equals(String.valueOf(document.getOrDefault("status", ACTIVE))))
                .map(IdentityService::toLink);
    }

    public static String officialExternal(String officialUuid) {
        String clean = required(officialUuid, "officialUuid").replace("-", "").toLowerCase(Locale.ROOT);
        if (!clean.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("officialUuid 必须是有效 UUID");
        return clean;
    }

    public Map<String, Object> adminPage(int page, int size, String keyword) {
        String query = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> filtered = repository.allLinks().stream()
                .filter(row -> query.isBlank() || matches(row, query))
                .toList();
        int normalizedPage = Math.max(1, page);
        int normalizedSize = Math.max(1, Math.min(size, 100));
        long offset = (long) (normalizedPage - 1) * normalizedSize;
        int from = offset >= filtered.size() ? filtered.size() : (int) offset;
        int to = Math.min(filtered.size(), from + normalizedSize);
        List<Map<String, Object>> records = filtered.subList(from, to).stream()
                .map(row -> (Map<String, Object>) new LinkedHashMap<>(row))
                .toList();
        return Map.of("records", records, "total", (long) filtered.size());
    }

    public Map<String, Object> importLinks(List<Map<String, Object>> records, String actor) {
        int imported = 0;
        int existing = 0;
        List<Map<String, Object>> conflicts = new ArrayList<>();
        if (records == null || records.size() > 1000) throw new IllegalArgumentException("单次最多导入 1000 条身份");
        for (Map<String, Object> record : records) {
            try {
                String userId = String.valueOf(record.getOrDefault("userId", ""));
                String type = String.valueOf(record.getOrDefault("type", ""));
                String provider = String.valueOf(record.getOrDefault("provider", "migration"));
                String externalId = String.valueOf(record.getOrDefault("externalId", ""));
                IdentityLink before = repository.findLink(identityId(type, provider, externalId))
                        .map(IdentityService::toLink).orElse(null);
                link(userId, type, provider, externalId, String.valueOf(record.getOrDefault("label", "")),
                        actor == null || actor.isBlank() ? "migration" : actor);
                if (before == null) imported++; else existing++;
            } catch (RuntimeException error) {
                conflicts.add(Map.of("record", record, "message", String.valueOf(error.getMessage())));
            }
        }
        return Map.of("imported", imported, "existing", existing, "conflicts", conflicts);
    }

    public void adminUnlink(String id, String actor, String reason) {
        String identityId = required(id, "id");
        Map<String, Object> existing = repository.findLink(identityId)
                .orElseThrow(() -> new IllegalArgumentException("身份关联不存在"));
        Map<String, Object> revoked = new LinkedHashMap<>(existing);
        revoked.put("status", "REVOKED");
        revoked.put("revokedAt", now());
        revoked.put("revokedBy", clean(actor, 120));
        revoked.put("revokeReason", clean(reason, 500));
        repository.saveLink(identityId, revoked);
    }

    private IdentityLink replayClaim(Map<String, Object> claim, String owner, String targetId) {
        Map<String, Object> existing = repository.findLink(targetId)
                .orElseThrow(() -> new IllegalStateException("认领关联不存在，不能重放"));
        String existingUser = required(String.valueOf(existing.get("userId")), "link.userId");
        if (!owner.equals(existingUser)) {
            throw new IllegalStateException("该身份已经绑定其他站点用户");
        }
        if (!ACTIVE.equals(String.valueOf(existing.getOrDefault("status", ACTIVE)))) {
            throw new IllegalStateException("身份关联已撤销，不能重放");
        }
        return toLink(existing);
    }

    private void ensureLinkAvailable(String owner, String id) {
        repository.findLink(id).ifPresent(existing -> {
            if (!ACTIVE.equals(String.valueOf(existing.getOrDefault("status", ACTIVE)))) {
                throw new IllegalStateException("身份关联已撤销，不能重新绑定");
            }
            String existingUser = required(String.valueOf(existing.get("userId")), "link.userId");
            if (!owner.equals(existingUser)) {
                throw new IllegalStateException("该身份已经绑定其他站点用户");
            }
        });
    }

    private long now() {
        return clock.millis();
    }

    private static boolean matches(Map<String, Object> row, String query) {
        return List.of("userId", "type", "provider", "externalId", "label", "source")
                .stream().map(key -> String.valueOf(row.getOrDefault(key, "")).toLowerCase(Locale.ROOT))
                .anyMatch(value -> value.contains(query));
    }

    private String randomCode(int length) {
        StringBuilder code = new StringBuilder(length + 1);
        for (int i = 0; i < length; i++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.substring(0, 4) + "-" + code.substring(4);
    }

    private static String identityId(String type, String provider, String externalId) {
        String normalizedType = normalizePart(type, "type");
        String normalizedProvider = normalizePart(provider, "provider");
        String normalizedExternal = normalizeExternal(normalizedType, normalizedProvider, externalId);
        return digest(normalizedType + "|" + normalizedProvider + "|" + normalizedExternal);
    }

    private static String normalizePart(String value, String field) {
        String clean = required(value, field).toLowerCase(Locale.ROOT);
        if (!clean.matches("[a-z0-9][a-z0-9._-]{0,63}")) {
            throw new IllegalArgumentException(field + " 格式不正确");
        }
        return clean;
    }

    private static String normalizeExternal(String type, String provider, String value) {
        String clean = required(value, "externalId");
        if ("offline-profile".equals(type) && "yglogin".equals(provider)) {
            if (!clean.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
                throw new IllegalArgumentException("externalId 必须是有效 UUID");
            }
            return UUID.fromString(clean).toString();
        }
        // External IDs are provider-owned identifiers. QQ, Bilibili and other
        // providers may be case-sensitive, so never apply generic lowercasing.
        return clean;
    }

    private static String required(String value, String field) {
        String clean = value == null ? "" : value.trim();
        if (clean.isBlank()) throw new IllegalArgumentException(field + " 不能为空");
        return clean;
    }

    private static String optional(String value) {
        if (value == null) return null;
        String clean = value.trim();
        return clean.isBlank() ? null : clean;
    }

    private static String optional(Object value) {
        return value == null ? null : optional(String.valueOf(value));
    }

    private static String clean(String value, int max) {
        String clean = value == null ? "" : value.trim();
        return clean.length() > max ? clean.substring(0, max) : clean;
    }

    private static long number(Object value) {
        return value instanceof Number number ? number.longValue() : Long.parseLong(String.valueOf(value));
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private static IdentityLink toLink(Map<String, Object> row) {
        return new IdentityLink(
                String.valueOf(row.get("id")), String.valueOf(row.get("userId")),
                String.valueOf(row.get("type")), String.valueOf(row.get("provider")),
                String.valueOf(row.get("externalId")), String.valueOf(row.getOrDefault("label", "")),
                String.valueOf(row.getOrDefault("source", "")), String.valueOf(row.getOrDefault("status", ACTIVE)),
                number(row.getOrDefault("createdAt", 0L)));
    }
}
