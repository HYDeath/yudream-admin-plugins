package online.yudream.plugin.marriagelookup;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/** In-memory SPI fake that reproduces the host forcing document id = storage key. */
final class FakeDocumentStore implements PluginDocumentStore {
    final Map<String, LinkedHashMap<String, Map<String, Object>>> collections = new LinkedHashMap<>();
    boolean hostForcesDocumentId = true;
    boolean roundTripNumbers = true;

    @Override
    public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
        Map<String, Object> stored = new LinkedHashMap<>(document);
        if (hostForcesDocumentId) stored.put("id", id);
        if (roundTripNumbers) {
            stored.replaceAll((key, value) -> value instanceof Integer number ? (long) number : value);
        }
        collections.computeIfAbsent(collection, ignored -> new LinkedHashMap<>()).put(id, stored);
        return new LinkedHashMap<>(stored);
    }

    @Override
    public Optional<Map<String, Object>> findById(String collection, String id) {
        Map<String, Object> record = collections.getOrDefault(collection, new LinkedHashMap<>()).get(id);
        return record == null ? Optional.empty() : Optional.of(new LinkedHashMap<>(record));
    }

    @Override
    public List<Map<String, Object>> findAll(String collection, int page, int size) {
        return collections.getOrDefault(collection, new LinkedHashMap<>()).values().stream()
                .skip((long) (page - 1) * size).limit(size)
                .map(record -> (Map<String, Object>) new LinkedHashMap<>(record)).toList();
    }

    @Override
    public List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> record : collections.getOrDefault(collection, new LinkedHashMap<>()).values()) {
            if (java.util.Objects.equals(record.get(field), value)) rows.add(new LinkedHashMap<>(record));
        }
        return rows;
    }

    @Override
    public long count(String collection) {
        return collections.getOrDefault(collection, new LinkedHashMap<>()).size();
    }

    @Override
    public void delete(String collection, String id) {
        collections.getOrDefault(collection, new LinkedHashMap<>()).remove(id);
    }
}
