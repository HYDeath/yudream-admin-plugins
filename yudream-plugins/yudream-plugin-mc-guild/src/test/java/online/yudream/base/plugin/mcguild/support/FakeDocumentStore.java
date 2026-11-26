package online.yudream.base.plugin.mcguild.support;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * 宿主文档存储的内存假实现：_id 字典序升序、单页硬上限 200、
 * findByField 走等值匹配（与宿主 Mongo 实现语义一致）。
 */
public final class FakeDocumentStore implements PluginDocumentStore {

    private static final int MAX_PAGE = 200;
    private final Map<String, Map<String, Map<String, Object>>> collections = new ConcurrentHashMap<>();

    @Override
    public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
        Map<String, Object> copy = new HashMap<>(document);
        copy.put("id", id);
        collections.computeIfAbsent(collection, key -> new ConcurrentHashMap<>()).put(id, copy);
        return copy;
    }

    @Override
    public Optional<Map<String, Object>> findById(String collection, String id) {
        return Optional.ofNullable(collections.getOrDefault(collection, Map.of()).get(id));
    }

    @Override
    public List<Map<String, Object>> findAll(String collection, int page, int size) {
        return slice(sorted(new ArrayList<>(collections.getOrDefault(collection, Map.of()).values())), page, size);
    }

    @Override
    public List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) {
        List<Map<String, Object>> matched = collections.getOrDefault(collection, Map.of()).values().stream()
                .filter(doc -> java.util.Objects.equals(doc.get(field), value))
                .toList();
        return slice(sorted(new ArrayList<>(matched)), page, size);
    }

    @Override
    public long count(String collection) {
        return collections.getOrDefault(collection, Map.of()).size();
    }

    @Override
    public void delete(String collection, String id) {
        Map<String, Map<String, Object>> rows = collections.get(collection);
        if (rows != null) {
            rows.remove(id);
        }
    }

    private static List<Map<String, Object>> sorted(List<Map<String, Object>> rows) {
        rows.sort(Comparator.comparing(row -> String.valueOf(row.get("id"))));
        return rows;
    }

    private static List<Map<String, Object>> slice(List<Map<String, Object>> rows, int page, int size) {
        int safeSize = size <= 0 ? MAX_PAGE : Math.min(size, MAX_PAGE);
        int safePage = page <= 0 ? 1 : page;
        int from = (safePage - 1) * safeSize;
        if (from >= rows.size()) {
            return List.of();
        }
        return new ArrayList<>(rows.subList(from, Math.min(from + safeSize, rows.size())));
    }
}
