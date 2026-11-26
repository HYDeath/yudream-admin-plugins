package online.yudream.plugin.qqbotautomation.infrastructure.activity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 所有自然键都包含连接，避免不同机器人之间串群或串成员。 */
public final class ActivityStore {
    public static final String POLICIES = "activity-policies";
    public static final String MEMBERS = "activity-members";
    public static final String RUNS = "activity-runs";
    public static final String GROUPS = "activity-groups";
    private static final int BATCH_SIZE = 200;
    private static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };
    private final PluginDocumentStore documents;

    public ActivityStore(PluginDocumentStore documents) { this.documents = documents; }

    public <T> Optional<T> find(String collection, String id, Class<T> type) {
        return documents.findById(collection, id).map(value -> JSON.convertValue(value, type));
    }

    public void save(String collection, String id, Object value) {
        Map<String, Object> document = JSON.convertValue(value, MAP_TYPE);
        document.put("id", id);
        documents.save(collection, id, document);
    }

    public void delete(String collection, String id) { documents.delete(collection, id); }

    public <T> List<T> all(String collection, Class<T> type) { return read(collection, null, null, type); }

    public <T> List<T> byField(String collection, String field, Object value, Class<T> type) {
        return read(collection, field, value, type);
    }

    private <T> List<T> read(String collection, String field, Object value, Class<T> type) {
        List<T> result = new ArrayList<>();
        for (int page = 1; ; page++) {
            var batch = field == null ? documents.findAll(collection, page, BATCH_SIZE)
                    : documents.findByField(collection, field, value, page, BATCH_SIZE);
            for (var row : batch) result.add(JSON.convertValue(row, type));
            if (batch.size() < BATCH_SIZE) return result;
        }
    }

    public static String key(String... parts) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                byte[] value = (part == null ? "" : part).getBytes(StandardCharsets.UTF_8);
                digest.update(Integer.toString(value.length).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) ':');
                digest.update(value);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
