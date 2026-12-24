package online.yudream.plugin.qqrobot.application.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * 旧官网迁来的老玩家是否还绑着旧机器人（EasyBot）。每个官网账号一行，行由服务器上的同步脚本按固定的「官网账号 → QQ 号」写入：
 * 旧机器人在玩家退群后会自动解绑，所以「还绑着」即视为在群内。官方机器人给不出 QQ 号，这里只作过渡；
 * 玩家用验证码关联过官方群身份后，以官方记录为准，不再看这里。
 */
public final class LegacyMembers {
    static final String COLLECTION = "legacy_member";
    /** IN 仍绑定；GONE 迁移来的老玩家但已没有绑定；NONE 不是迁移来的账号。 */
    public enum State { IN, GONE, NONE }

    private final PluginDocumentStore documents;

    public LegacyMembers(PluginDocumentStore documents) {
        this.documents = documents;
    }

    public State state(Long owner) {
        var row = documents.findById(COLLECTION, owner.toString());
        if (row.isEmpty()) return State.NONE;
        return Boolean.TRUE.equals(row.get().get("bound")) ? State.IN : State.GONE;
    }

    /** 登记着这个 QQ 号的官网账号；没有或不止一个时为空。 */
    Optional<Long> owner(String qq) {
        if (qq == null || !qq.matches("[0-9]{5,12}")) return Optional.empty();
        var rows = documents.findByField(COLLECTION, "qq", qq, 1, 2);
        return rows.size() == 1 ? Optional.of(Long.valueOf(String.valueOf(rows.getFirst().get("owner")))) : Optional.empty();
    }

    /** 这个官网账号登记的是不是这个 QQ 号；同一个 QQ 登记了多个账号时，也能逐个核对。 */
    boolean registered(Long owner, String qq) {
        return qq != null && documents.findById(COLLECTION, owner.toString()).filter(row -> qq.equals(String.valueOf(row.get("qq")))).isPresent();
    }

    /** 同步脚本发现解绑时把该行标为待踢；逐个处理，处理失败的留到下一轮。 */
    void drain(Consumer<Long> kick) {
        for (var row : documents.findByField(COLLECTION, "kick", true, 1, 200)) {
            try {
                kick.accept(Long.valueOf(String.valueOf(row.get("owner"))));
            } catch (RuntimeException | LinkageError error) {
                System.getLogger("qqrobot").log(System.Logger.Level.WARNING, "老玩家解绑踢出未完成，稍后重试: " + error.getClass().getSimpleName());
                continue;
            }
            Map<String, Object> next = new LinkedHashMap<>(row);
            next.put("kick", false);
            documents.save(COLLECTION, String.valueOf(row.get("owner")), next);
        }
    }
}
