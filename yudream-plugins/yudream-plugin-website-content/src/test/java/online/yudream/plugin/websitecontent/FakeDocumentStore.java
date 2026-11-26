package online.yudream.plugin.websitecontent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/** In-memory SPI fake, including upsert semantics and failures before/after a durable write. */
final class FakeDocumentStore implements PluginDocumentStore {
    final Map<String, LinkedHashMap<String, Map<String, Object>>> collections = new LinkedHashMap<>();
    final List<List<Object>> pageCalls = new ArrayList<>();
    int reads;
    int saves;
    int failSave = -1;
    boolean commitBeforeFailure;
    int finds;
    int failFind = -1;
    int mutateOnFind = -1;
    Runnable mutation;

    void seed(String collection, String id, Map<String, Object> record) {
        collections.computeIfAbsent(collection, ignored -> new LinkedHashMap<>()).put(id, new LinkedHashMap<>(record));
    }

    @Override
    public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
        saves++;
        if (saves == failSave && !commitBeforeFailure) throw new IllegalStateException("private storage error");
        seed(collection, id, document);
        if (saves == failSave) throw new IllegalStateException("uncertain commit, private storage error");
        return new LinkedHashMap<>(document);
    }

    @Override
    public Optional<Map<String, Object>> findById(String collection, String id) {
        reads++;
        finds++;
        if (finds == failFind) throw new IllegalStateException("private read error");
        if (finds == mutateOnFind) mutation.run();
        Map<String, Object> record = collections.getOrDefault(collection, new LinkedHashMap<>()).get(id);
        return record == null ? Optional.empty() : Optional.of(new LinkedHashMap<>(record));
    }

    @Override
    public List<Map<String, Object>> findAll(String collection, int page, int size) {
        reads++;
        pageCalls.add(List.of(collection, page, size));
        return collections.getOrDefault(collection, new LinkedHashMap<>()).values().stream()
                .skip((long) (page - 1) * size).limit(size).map(record -> (Map<String, Object>) new LinkedHashMap<>(record)).toList();
    }

    @Override
    public List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) {
        throw new AssertionError("findByField must not be used");
    }

    @Override
    public long count(String collection) {
        reads++;
        return collections.getOrDefault(collection, new LinkedHashMap<>()).size();
    }

    /** Import tests keep this false so any delete fails; changelog authoring tests opt in. */
    boolean allowDelete;

    @Override
    public void delete(String collection, String id) {
        if (!allowDelete) throw new AssertionError("import must never delete or roll back");
        collections.getOrDefault(collection, new LinkedHashMap<>()).remove(id);
    }
}
