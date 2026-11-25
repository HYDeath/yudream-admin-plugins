package online.yudream.plugin.litebansquery;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

final class FakeDocumentStore implements PluginDocumentStore {
    final Map<String, LinkedHashMap<String, Map<String, Object>>> collections = new LinkedHashMap<>();
    int reads;
    int saves;
    int failSave = -1;
    boolean roundTripNumbers;
    boolean hostForcesDocumentId;

    void seed(String collection, String id, Map<String, Object> record) {
        collections.computeIfAbsent(collection, ignored -> new LinkedHashMap<>()).put(id, copy(record));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> copy(Map<String, Object> record) {
        Map<String, Object> result = new LinkedHashMap<>();
        record.forEach((key, value) -> result.put(key, roundTrip(value)));
        return result;
    }

    private Object roundTrip(Object value) {
        if (!roundTripNumbers) return value;
        if (value instanceof Long number && number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE) {
            return number.intValue();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, nested) -> result.put((String) key, roundTrip(nested)));
            return result;
        }
        if (value instanceof List<?> list) return list.stream().map(this::roundTrip).toList();
        return value;
    }

    @Override
    public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
        saves++;
        if (saves == failSave) throw new IllegalStateException("storage failure");
        Map<String, Object> stored = copy(document);
        if (hostForcesDocumentId) stored.put("id", id);
        collections.computeIfAbsent(collection, ignored -> new LinkedHashMap<>()).put(id, stored);
        return new LinkedHashMap<>(document);
    }

    @Override
    public Optional<Map<String, Object>> findById(String collection, String id) {
        reads++;
        Map<String, Object> record = collections.getOrDefault(collection, new LinkedHashMap<>()).get(id);
        return record == null ? Optional.empty() : Optional.of(new LinkedHashMap<>(record));
    }

    @Override
    public List<Map<String, Object>> findAll(String collection, int page, int size) {
        reads++;
        return collections.getOrDefault(collection, new LinkedHashMap<>()).values().stream()
                .skip((long) (page - 1) * size).limit(size)
                .map(record -> (Map<String, Object>) new LinkedHashMap<>(record)).toList();
    }

    @Override
    public List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) {
        throw new AssertionError("history query must filter the bounded snapshot in the service");
    }

    @Override
    public long count(String collection) {
        reads++;
        return collections.getOrDefault(collection, new LinkedHashMap<>()).size();
    }

    @Override
    public void delete(String collection, String id) {
        throw new AssertionError("snapshot import must never delete");
    }
}
