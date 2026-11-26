package online.yudream.plugin.gameassistant;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class TestDocuments implements PluginDocumentStore {
    private final Map<String, Map<String, Map<String, Object>>> values = new ConcurrentHashMap<>();
    @Override public Map<String, Object> save(String collection, String id, Map<String, Object> doc) { values.computeIfAbsent(collection, key -> new ConcurrentHashMap<>()).put(id, Map.copyOf(doc)); return doc; }
    @Override public Optional<Map<String, Object>> findById(String collection, String id) { return Optional.ofNullable(values.getOrDefault(collection, Map.of()).get(id)); }
    @Override public List<Map<String, Object>> findAll(String collection, int page, int size) { return values.getOrDefault(collection, Map.of()).entrySet().stream().sorted(Map.Entry.comparingByKey()).skip((long) (page - 1) * size).limit(size).map(Map.Entry::getValue).toList(); }
    @Override public List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) { return values.getOrDefault(collection, Map.of()).entrySet().stream().sorted(Map.Entry.comparingByKey()).map(Map.Entry::getValue).filter(doc -> Objects.equals(value, doc.get(field))).skip((long) (page - 1) * size).limit(size).toList(); }
    @Override public long count(String collection) { return values.getOrDefault(collection, Map.of()).size(); }
    @Override public void delete(String collection, String id) { values.getOrDefault(collection, Map.of()).remove(id); }
}
