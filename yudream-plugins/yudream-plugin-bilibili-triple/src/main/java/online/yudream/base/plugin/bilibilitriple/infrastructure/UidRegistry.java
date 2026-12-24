package online.yudream.base.plugin.bilibilitriple.infrastructure;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * B 站 UID 与官网账号的永久对应：任何方式核验出 UID 后都记下来，一个 UID 只属于一个官网账号。
 * 解绑、凭据过期、删除官网账号都不清除，只能由管理员逐个释放。
 *
 * <p>按 UID 分到 256 个文档，用修订号比较后写入，多个请求同时登记同一个 UID 时只有一个成功。</p>
 */
public final class UidRegistry {
    /**
     * @param owners     正常只有一个；升级前同一 UID 已被多个账号用过时保留全部，留给管理员处理
     * @param releasedAt 最近一次管理员释放的时间，释放前的旧记录不再导入
     */
    public record Entry(String mid, List<String> owners, String name, String face, String method,
                        long firstAt, long lastAt, long releasedAt) {
        public boolean conflict() { return owners.size() > 1; }
    }
    /** 登记方式：想换成这个号但被拒绝。只占住 UID，本人也不能用它核验。 */
    public static final String SWITCH = "switch";
    private static final String COLLECTION = "uid_registry";
    private static final int SHARDS = 256;
    public static final String TAKEN = "这个 B 站账号已经在本站核验过，不能再用于当前官网账号。请换成你自己的 B 站账号，或联系管理员核对。";
    private final PluginDocumentStore docs;
    /** 只用于查询；写入以数据库里的文档为准。 */
    private final Map<String, Entry> view = new ConcurrentHashMap<>();

    public UidRegistry(PluginDocumentStore docs) {
        this.docs = docs;
        Set<String> present = new HashSet<>();
        for (int page = 1; ; page++) {
            var rows = docs.findAll(COLLECTION, page, 100);
            for (var row : rows) { present.add(String.valueOf(row.get("shard"))); read(row).values().forEach(entry -> view.put(entry.mid(), entry)); }
            if (rows.size() < 100) break;
        }
        // 分片在对外提供服务前建好，之后一律用比较后写入
        for (int i = 0; i < SHARDS; i++) {
            String shard = "s" + i;
            if (!present.contains(shard)) docs.save(COLLECTION, shard, Map.of("shard", shard, "revision", 0L, "entries", List.of()));
        }
    }

    /** 登记一个已核验的 UID；已属于其他官网账号时拒绝，不透露是哪个账号。同一账号可重复核验。 */
    public void claim(String mid, String userId, String name, String face, String method, long now) {
        update(mid, old -> {
            if (old != null && !old.owners().isEmpty() && !old.owners().contains(userId)) throw new IllegalStateException(TAKEN);
            boolean fresh = old == null || old.owners().isEmpty();
            return new Entry(mid, fresh ? List.of(userId) : old.owners(), pick(name, old == null ? "" : old.name()),
                    pick(face, old == null ? "" : old.face()), method, fresh ? now : old.firstAt(), now, old == null ? 0 : old.releasedAt());
        });
    }

    /** 导入升级前的核验记录；时间不明传 0。同一 UID 出现多个账号时全部记下并标为冲突，不替管理员决定。 */
    public void restore(String mid, String userId, String name, String method, long at) {
        if (mid == null || !mid.matches("[1-9][0-9]{0,19}") || userId == null || userId.isBlank()) return;
        var known = view.get(mid);
        if (known != null && (known.owners().contains(userId) || known.releasedAt() > 0 && at <= known.releasedAt())) return;
        update(mid, old -> {
            if (old == null) return new Entry(mid, List.of(userId), pick(name, ""), "", method, at, at, 0);
            if (old.owners().contains(userId)) return old;
            var owners = new ArrayList<>(old.owners()); owners.add(userId);
            return new Entry(mid, List.copyOf(owners), pick(old.name(), pick(name, "")), old.face(), old.method(), old.firstAt(), Math.max(old.lastAt(), at), old.releasedAt());
        });
    }

    public void release(String mid, String userId, long now) {
        update(mid, old -> {
            if (old == null || !old.owners().contains(userId)) throw new IllegalArgumentException("这个 UID 没有登记在该账号下");
            return new Entry(mid, old.owners().stream().filter(owner -> !owner.equals(userId)).toList(), old.name(), old.face(),
                    old.method(), old.firstAt(), old.lastAt(), now);
        });
    }

    public boolean owns(String userId, String mid) { var entry = view.get(mid); return entry != null && entry.owners().contains(userId); }
    public Optional<Entry> find(String mid) { return Optional.ofNullable(mid == null ? null : view.get(mid)).filter(entry -> !entry.owners().isEmpty()); }
    public List<Entry> ofUser(String userId) { return all().stream().filter(entry -> entry.owners().contains(userId)).toList(); }
    /** 这个官网账号真正在用的 B 站号，不含换号被拒的。 */
    public List<Entry> usable(String userId) { return ofUser(userId).stream().filter(entry -> !SWITCH.equals(entry.method())).toList(); }
    /** 已经登记过别的 B 站号，不能再换成 mid。管理员释放旧号后恢复。 */
    public boolean lockedOut(String userId, String mid) {
        var mine = usable(userId);
        return !mine.isEmpty() && mine.stream().noneMatch(entry -> entry.mid().equals(mid));
    }
    public List<Entry> all() {
        return view.values().stream().filter(entry -> !entry.owners().isEmpty())
                .sorted(Comparator.comparing(Entry::conflict).thenComparing(Entry::lastAt).reversed().thenComparing(Entry::mid)).toList();
    }

    private void update(String mid, UnaryOperator<Entry> change) {
        String shard = "s" + Math.floorMod(mid.hashCode(), SHARDS);
        for (int attempt = 0; attempt < 20; attempt++) {
            var row = docs.findById(COLLECTION, shard).orElseThrow(() -> new IllegalStateException("B 站账号记录暂不可用，请稍后重试"));
            var entries = read(row);
            var next = change.apply(entries.get(mid));
            if (next.equals(entries.get(mid))) { view.put(mid, next); return; }
            entries.put(mid, next);
            long revision = ((Number) row.get("revision")).longValue();
            if (docs.updateIfFieldAtMost(COLLECTION, shard, "revision", revision, Map.of("shard", shard, "revision", revision + 1,
                    "entries", entries.values().stream().map(UidRegistry::document).toList()))) {
                view.put(mid, next);
                return;
            }
        }
        throw new IllegalStateException("B 站账号记录正在变更，请重试");
    }

    private static Map<String,Object> document(Entry e) {
        return Map.of("mid", e.mid(), "owners", e.owners(), "name", e.name(), "face", e.face(), "method", e.method(),
                "firstAt", e.firstAt(), "lastAt", e.lastAt(), "releasedAt", e.releasedAt());
    }
    private static Map<String, Entry> read(Map<String,Object> row) {
        Map<String, Entry> out = new LinkedHashMap<>();
        if (row.get("entries") instanceof List<?> list) for (Object item : list) if (item instanceof Map<?,?> e) {
            var owners = e.get("owners") instanceof List<?> values ? values.stream().map(String::valueOf).toList() : List.<String>of();
            var entry = new Entry(text(e, "mid"), owners, text(e, "name"), text(e, "face"), text(e, "method"), time(e, "firstAt"), time(e, "lastAt"), time(e, "releasedAt"));
            out.put(entry.mid(), entry);
        }
        return out;
    }
    private static String pick(String value, String fallback) { return value == null || value.isBlank() ? fallback : value.strip().substring(0, Math.min(500, value.strip().length())); }
    private static String text(Map<?,?> map, String key) { Object value = map.get(key); return value == null ? "" : String.valueOf(value); }
    private static long time(Map<?,?> map, String key) { return map.get(key) instanceof Number number ? number.longValue() : 0; }
}
