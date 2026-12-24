package online.yudream.base.plugin.bilibilitriple.infrastructure;

import java.util.*;
import online.yudream.base.plugin.bilibilitriple.application.BiliGateway.Session;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/** Metadata and unique ownership are committed together with a monotonic revision. */
public final class BindingRepository {
    public record Binding(String userId, String mid, String name, String secretRef, long boundAt) { }
    private static final String COLLECTION = "ownership";
    private final PluginDocumentStore docs;
    private final PluginSecretStore secrets;
    public BindingRepository(PluginDocumentStore docs, PluginSecretStore secrets) {
        this.docs = docs; this.secrets = secrets;
        // Provisioned before handlers are exposed. Runtime updates always use CAS, never an unconditional save.
        if (docs.findById(COLLECTION, "global").isEmpty()) docs.save(COLLECTION, "global", Map.of("revision", 0L, "bindings", List.of()));
        // 旧版本随正式绑定存过完整会话，现在绑定只记归属，凭证统一由 LoginStore 保管：启动时删掉，玩家重新扫一次码即可
        all().stream().map(Binding::secretRef).filter(ref -> !ref.isBlank()).forEach(secrets::delete);
    }
    public Optional<Binding> find(String userId) { return all().stream().filter(b -> b.userId().equals(userId)).findFirst(); }
    public List<Binding> all() { return read(docs.findById(COLLECTION, "global").orElseThrow()); }
    public void requireOwnershipAvailable(String userId, String mid) {
        if (all().stream().anyMatch(binding -> binding.mid().equals(mid) && !binding.userId().equals(userId))) {
            throw new IllegalStateException("该 B站账号无法用于当前账户，请联系管理员核对归属");
        }
    }
    public synchronized Binding confirm(String userId, Session session, long now) {
            for (int attempt = 0; attempt < 8; attempt++) {
                Map<String,Object> state = docs.findById(COLLECTION, "global").orElseThrow();
                List<Binding> entries = new ArrayList<>(read(state));
                Optional<Binding> mine = entries.stream().filter(b -> b.userId().equals(userId)).findFirst();
                if (mine.isPresent() && !mine.get().mid().equals(session.mid())) throw new IllegalStateException("当前账号已正式绑定其他 B站账号，请联系管理员");
                if (entries.stream().anyMatch(b -> b.mid().equals(session.mid()) && !b.userId().equals(userId))) throw new IllegalStateException("该 B站账号无法绑定，请联系管理员核对归属");
                if (mine.isEmpty() && entries.size() >= 5000) throw new IllegalStateException("绑定存储容量已达上限，请联系管理员");
                Binding binding = new Binding(userId, session.mid(), session.name(), "", mine.map(Binding::boundAt).orElse(now));
                entries.removeIf(b -> b.userId().equals(userId));
                entries.add(binding);
                long revision = ((Number) state.get("revision")).longValue();
                if (docs.updateIfFieldAtMost(COLLECTION, "global", "revision", revision, document(entries, revision + 1))) {
                    mine.map(Binding::secretRef).filter(ref -> !ref.isBlank()).ifPresent(secrets::delete);
                    return binding;
                }
            }
            throw new IllegalStateException("绑定数据正在变更，请重试");
    }
    public synchronized void unbind(String userId) {
        for (int attempt = 0; attempt < 8; attempt++) {
            Map<String,Object> state = docs.findById(COLLECTION, "global").orElseThrow();
            List<Binding> entries = new ArrayList<>(read(state));
            Binding existing = entries.stream().filter(b -> b.userId().equals(userId)).findFirst().orElseThrow(() -> new IllegalArgumentException("绑定不存在"));
            entries.remove(existing);
            long revision = ((Number) state.get("revision")).longValue();
            if (docs.updateIfFieldAtMost(COLLECTION, "global", "revision", revision, document(entries, revision + 1))) { if (!existing.secretRef().isBlank()) secrets.delete(existing.secretRef()); return; }
        }
        throw new IllegalStateException("绑定数据正在变更，请重试");
    }
    private static Map<String,Object> document(List<Binding> values, long revision) {
        return Map.of("revision", revision, "bindings", values.stream().map(b -> Map.<String,Object>of("userId", b.userId(), "mid", b.mid(), "name", b.name(), "secretRef", b.secretRef(), "boundAt", b.boundAt())).toList());
    }
    private List<Binding> read(Map<String,Object> doc) {
        if (!(doc.get("bindings") instanceof List<?> list)) return List.of();
        return list.stream().map(value -> {
            Map<?,?> map = (Map<?,?>) value;
            return new Binding(String.valueOf(map.get("userId")), String.valueOf(map.get("mid")), String.valueOf(map.get("name")), String.valueOf(map.get("secretRef")), ((Number) map.get("boundAt")).longValue());
        }).toList();
    }
}
