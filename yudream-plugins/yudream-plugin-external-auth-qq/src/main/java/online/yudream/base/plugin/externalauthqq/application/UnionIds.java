package online.yudream.base.plugin.externalauthqq.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/** 开启比对后，各 QQ 登录取 unionid 的结果。只存 unionid 的摘要，用来判断是否相同。 */
public final class UnionIds {
    private static final String COLLECTION = "external_auth_qq_union";
    private final PluginDocumentStore docs;
    private final Function<String, Optional<Long>> userByOpenId;

    public UnionIds(PluginDocumentStore docs, Function<String, Optional<Long>> userByOpenId) {
        this.docs = docs;
        this.userByOpenId = userByOpenId;
    }

    void save(String openid, String unionId, String state) {
        var row = new LinkedHashMap<String, Object>();
        row.put("openid", openid);
        row.put("union", unionId.isBlank() ? "" : hash(unionId));
        row.put("state", state);
        row.put("at", System.currentTimeMillis());
        docs.save(COLLECTION, hash(openid), row);
    }

    public Optional<Boolean> matches(Long userId, String unionId) {
        if (userId == null || unionId == null || unionId.isBlank()) return Optional.empty();
        for (int page = 1; ; page++) {
            List<Map<String, Object>> rows = docs.findAll(COLLECTION, page, 200);
            for (var row : rows) {
                if (String.valueOf(row.get("union")).isBlank()) continue;
                // 首次登录时账号可能还没建好，所以比对时才按 openid 找账号
                if (userByOpenId.apply(String.valueOf(row.get("openid"))).filter(id -> Objects.equals(id, userId)).isPresent()) {
                    return Optional.of(hash(unionId.trim()).equals(row.get("union")));
                }
            }
            if (rows.size() < 200) return Optional.empty();
        }
    }

    /** 用这个 unionid 登录过的官网账号；没有登录过，或（异常情况）对应多个账号时为空。 */
    public Optional<Long> owner(String unionId) {
        if (unionId == null || unionId.isBlank()) return Optional.empty();
        var found = docs.findByField(COLLECTION, "union", hash(unionId.trim()), 1, 20).stream()
                .map(row -> userByOpenId.apply(String.valueOf(row.get("openid")))).flatMap(Optional::stream).distinct().toList();
        return found.size() == 1 ? Optional.of(found.getFirst()) : Optional.empty();
    }

    /** 各状态的次数：ok 取到 / absent 没有返回 / error-错误码（如没有权限）/ request-failed。 */
    public Map<String, Long> summary() {
        var result = new HashMap<String, Long>();
        for (var row : docs.findAll(COLLECTION, 1, 1000)) result.merge(String.valueOf(row.get("state")), 1L, Long::sum);
        return result;
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
