package online.yudream.base.plugin.geetest.application;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 内存版文档存储，语义对齐宿主 MongoPluginDocumentStore：
 * {@code updateIfFieldAtMost} 必须做真正的条件更新（读-比对-写在同一把锁内），
 * 否则「票据只能消费一次」的测试就是自欺欺人。
 */
public class MemoryDocumentStore implements PluginDocumentStore {

    private final Map<String, Map<String, Map<String, Object>>> data = new LinkedHashMap<>();

    @Override
    public synchronized Map<String, Object> save(String collection, String id, Map<String, Object> document) {
        Map<String, Object> stored = new LinkedHashMap<>(document);
        stored.put("id", id);
        data.computeIfAbsent(collection, key -> new LinkedHashMap<>()).put(id, stored);
        return new LinkedHashMap<>(stored);
    }

    @Override
    public synchronized Optional<Map<String, Object>> findById(String collection, String id) {
        Map<String, Object> doc = data.getOrDefault(collection, Map.of()).get(id);
        return doc == null ? Optional.empty() : Optional.of(new LinkedHashMap<>(doc));
    }

    @Override
    public synchronized List<Map<String, Object>> findAll(String collection, int page, int size) {
        List<Map<String, Object>> all = new ArrayList<>();
        data.getOrDefault(collection, Map.of()).values().forEach(doc -> all.add(new LinkedHashMap<>(doc)));
        return all;
    }

    @Override
    public synchronized List<Map<String, Object>> findByField(String collection, String field, Object value,
                                                              int page, int size) {
        List<Map<String, Object>> out = new ArrayList<>();
        data.getOrDefault(collection, Map.of()).values().forEach(doc -> {
            if (Objects.equals(doc.get(field), value)) {
                out.add(new LinkedHashMap<>(doc));
            }
        });
        return out;
    }

    @Override
    public synchronized long count(String collection) {
        return data.getOrDefault(collection, Map.of()).size();
    }

    /** 与宿主一致：仅当字段存在且 ≤ maximum 时才写入，否则返回 false。 */
    @Override
    public synchronized boolean updateIfFieldAtMost(String collection, String id, String field, long maximum,
                                                    Map<String, Object> document) {
        Map<String, Object> existing = data.getOrDefault(collection, Map.of()).get(id);
        if (existing == null) {
            return false;
        }
        Object current = existing.get(field);
        long value = current instanceof Number n ? n.longValue()
                : Long.parseLong(String.valueOf(current == null ? "0" : current));
        if (value > maximum) {
            return false;
        }
        Map<String, Object> next = new LinkedHashMap<>(document);
        next.put("id", id);
        data.get(collection).put(id, next);
        return true;
    }

    @Override
    public synchronized void delete(String collection, String id) {
        data.getOrDefault(collection, new LinkedHashMap<>()).remove(id);
    }
}
