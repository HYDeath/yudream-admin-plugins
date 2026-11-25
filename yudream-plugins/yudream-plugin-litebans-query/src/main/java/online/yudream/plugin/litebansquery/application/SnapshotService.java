package online.yudream.plugin.litebansquery.application;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import online.yudream.plugin.litebansquery.domain.SnapshotException;
import online.yudream.plugin.litebansquery.domain.SnapshotSchema;
import online.yudream.plugin.litebansquery.infrastructure.SnapshotRepository;

public final class SnapshotService {
    private static final Set<String> HISTORY_PUBLIC_FIELDS = Set.of(
            "id", "type", "uuid", "playerName", "staffName", "staffUuid", "reason", "time", "until", "active",
            "removedByName", "removedByUuid", "removedByDate", "removedReason", "server", "evidenceCount");
    private static final Set<String> EVIDENCE_PUBLIC_FIELDS = Set.of(
            "caseType", "caseId", "id", "description", "images", "createdAt");
    private final SnapshotRepository repository;
    private final SnapshotSchema schema;

    public SnapshotService(SnapshotRepository repository, SnapshotSchema schema) {
        this.repository = repository;
        this.schema = schema;
    }

    public synchronized Map<String, Object> status() {
        Optional<Map<String, Object>> meta = repository.find(SnapshotRepository.META, SnapshotRepository.META_ID);
        boolean configured = historyConfigured(meta);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("mode", "snapshot");
        result.put("configured", configured);
        result.put("snapshotAt", configured ? meta.orElseThrow().get("snapshotAt") : null);
        result.put("total", configured ? repository.count(SnapshotRepository.RECORDS) : 0L);
        return result;
    }

    public synchronized Map<String, Object> history(String player, int page, int limit) {
        requireConfigured();
        if (page < 1 || limit < 1 || limit > 200 || (long) (page - 1) * limit > Integer.MAX_VALUE) {
            throw new SnapshotException(400, "INVALID_PAGE", "page 必须为正整数，limit 为 1 至 200");
        }
        String filter = player == null ? null : player.toLowerCase(Locale.ROOT);
        List<Map<String, Object>> filtered = new ArrayList<>();
        for (Map<String, Object> record : repository.all(SnapshotRepository.RECORDS)) {
            if (filter == null || matchesPlayer(record, filter)) filtered.add(projectHistory(record));
        }
        filtered.sort(Comparator.comparingLong(SnapshotService::time).reversed()
                .thenComparing(row -> (String) row.get("id")));
        Map<String, Long> stats = new LinkedHashMap<>();
        for (String type : List.of("bans", "mutes", "warns", "kicks")) stats.put(type, 0L);
        for (Map<String, Object> row : filtered) {
            String type = (String) row.get("type");
            stats.computeIfPresent(type + "s", (ignored, count) -> count + 1);
        }
        int from = (page - 1) * limit;
        int to = Math.min(filtered.size(), from + limit);
        List<Map<String, Object>> rows = from >= filtered.size() ? List.of() : List.copyOf(filtered.subList(from, to));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rows", rows);
        result.put("total", (long) filtered.size());
        result.put("stats", stats);
        result.put("page", page);
        result.put("limit", limit);
        result.put("mode", "snapshot");
        result.put("snapshotAt", snapshotAt());
        return result;
    }

    public synchronized List<Map<String, Object>> evidence(String type, String id) {
        requireEvidenceConfigured();
        if (!SnapshotSchema.types().contains(type)) throw new SnapshotException(400, "INVALID_QUERY", "type 无效");
        if (id == null || id.isBlank()) throw new SnapshotException(400, "INVALID_QUERY", "id 必须提供");
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> record : repository.all(SnapshotRepository.EVIDENCE)) {
            if (type.equals(record.get("caseType")) && id.equals(record.get("caseId"))) {
                result.add(projectEvidence(record));
            }
        }
        result.sort(Comparator.comparingLong(SnapshotService::createdAt)
                .thenComparing(row -> (String) row.get("id")));
        return List.copyOf(result);
    }

    public synchronized ImportResult importHistory(String body) {
        SnapshotSchema.ImportBatch batch = schema.parseHistoryImport(body);
        ImportProgress progress = importRecords(SnapshotRepository.RECORDS, batch.records(), batch.snapshotAt(), false);
        markSnapshot(batch.snapshotAt(), batch.source(), true);
        return progress.result("history", batch.snapshotAt(), batch.source());
    }

    public synchronized ImportResult importEvidence(String body) {
        SnapshotSchema.ImportBatch batch = schema.parseEvidenceImport(body);
        ImportProgress progress = importRecords(SnapshotRepository.EVIDENCE, batch.records(), batch.snapshotAt(), true);
        markSnapshot(batch.snapshotAt(), batch.source(), false);
        return progress.result("evidence", batch.snapshotAt(), batch.source());
    }

    public record ImportResult(String kind, long snapshotAt, String source, int requested, int inserted, int skipped,
                               List<String> insertedIds, List<String> skippedIds, String mode) {}

    private ImportProgress importRecords(String collection, List<Map<String, Object>> records, long snapshotAt,
                                         boolean evidence) {
        Map<String, Map<String, Object>> unique = new LinkedHashMap<>();
        List<String> skipped = new ArrayList<>();
        for (Map<String, Object> record : records) {
            String key = evidence
                    ? SnapshotSchema.evidenceKey((String) record.get("caseType"), (String) record.get("caseId"), (String) record.get("id"))
                    : SnapshotSchema.key((String) record.get("type"), (String) record.get("id"));
            Map<String, Object> previous = unique.putIfAbsent(key, record);
            if (previous != null) {
                if (!equivalent(previous, record, evidence)) throw conflict(List.of((String) record.get("id")));
                skipped.add((String) record.get("id"));
            }
        }
        List<String> conflicts = new ArrayList<>();
        List<Map.Entry<String, Map<String, Object>>> pending = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : unique.entrySet()) {
            Optional<Map<String, Object>> existing = repository.find(collection, entry.getKey());
            if (existing.isEmpty()) pending.add(entry);
            else if (equivalent(existing.get(), entry.getValue(), evidence)) skipped.add((String) entry.getValue().get("id"));
            else conflicts.add((String) entry.getValue().get("id"));
        }
        if (!conflicts.isEmpty()) throw conflict(conflicts);
        List<String> inserted = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : pending) {
            try {
                Optional<Map<String, Object>> existing = repository.find(collection, entry.getKey());
                if (existing.isPresent()) {
                    if (!equivalent(existing.get(), entry.getValue(), evidence)) {
                        throw conflict(List.of((String) entry.getValue().get("id")));
                    }
                    skipped.add((String) entry.getValue().get("id"));
                } else {
                    Map<String, Object> stored = new LinkedHashMap<>(entry.getValue());
                    stored.put("_snapshotAt", snapshotAt);
                    stored.put("_source", SnapshotSchema.SOURCE);
                    repository.save(collection, entry.getKey(), stored);
                    inserted.add((String) entry.getValue().get("id"));
                }
            } catch (SnapshotException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new SnapshotException(503, "IMPORT_PARTIAL_FAILURE",
                        "存储写入失败，可能已部分完成；可原样重试整批，等价记录跳过，冲突不覆盖",
                        Map.of("insertedIds", List.copyOf(inserted), "failedId", entry.getValue().get("id"),
                                "retrySafe", true));
            }
        }
        return new ImportProgress(records.size(), inserted, skipped);
    }

    private void markSnapshot(long snapshotAt, String source, boolean historyImport) {
        Optional<Map<String, Object>> previous = metadata();
        boolean historyConfigured = historyImport || historyConfigured(previous);
        boolean evidenceConfigured = !historyImport || evidenceConfigured(previous) || historyConfigured;
        try {
            repository.save(SnapshotRepository.META, SnapshotRepository.META_ID,
                    Map.of("configured", historyConfigured, "historyConfigured", historyConfigured,
                            "evidenceConfigured", evidenceConfigured, "snapshotAt", snapshotAt,
                            "source", source, "mode", "snapshot"));
        } catch (RuntimeException e) {
            throw new SnapshotException(503, "IMPORT_PARTIAL_FAILURE",
                    "记录已写入但快照标记未能保存；请原样重试导入以确认 configured", Map.of("retrySafe", true));
        }
    }

    private Optional<Map<String, Object>> metadata() {
        return repository.find(SnapshotRepository.META, SnapshotRepository.META_ID);
    }

    private boolean historyConfigured(Optional<Map<String, Object>> meta) {
        return meta.isPresent() && (Boolean.TRUE.equals(meta.get().get("historyConfigured"))
                || (Boolean.TRUE.equals(meta.get().get("configured")) && !meta.get().containsKey("historyConfigured")))
                && meta.get().get("snapshotAt") instanceof Number;
    }

    private boolean evidenceConfigured(Optional<Map<String, Object>> meta) {
        return meta.isPresent() && (Boolean.TRUE.equals(meta.get().get("evidenceConfigured"))
                || historyConfigured(meta)) && meta.get().get("snapshotAt") instanceof Number;
    }

    private void requireConfigured() {
        if (!historyConfigured(metadata())) {
            throw new SnapshotException(503, "SNAPSHOT_NOT_CONFIGURED",
                    "尚未导入 LiteBans 合法公开 API 快照，请先通过管理端导入");
        }
    }

    private void requireEvidenceConfigured() {
        if (!evidenceConfigured(metadata())) {
            throw new SnapshotException(503, "SNAPSHOT_NOT_CONFIGURED",
                    "尚未导入 LiteBans 合法公开 API 快照，请先通过管理端导入");
        }
    }

    private long snapshotAt() {
        Map<String, Object> meta = metadata().orElseThrow();
        return ((Number) meta.get("snapshotAt")).longValue();
    }

    private static boolean matchesPlayer(Map<String, Object> record, String filter) {
        Object uuid = record.get("uuid");
        Object name = record.get("playerName");
        boolean uuidMatches = uuid instanceof String uuidValue && uuidValue.toLowerCase(Locale.ROOT).equals(filter);
        boolean nameMatches = name instanceof String nameValue && nameValue.toLowerCase(Locale.ROOT).contains(filter);
        return uuidMatches || nameMatches;
    }

    private static long time(Map<String, Object> row) {
        Object value = row.get("time");
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static long createdAt(Map<String, Object> row) {
        Object value = row.get("createdAt");
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static Map<String, Object> projectHistory(Map<String, Object> record) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String field : List.of("id", "type", "uuid", "playerName", "staffName", "staffUuid", "reason", "time", "until", "active",
                "removedByName", "removedByUuid", "removedByDate", "removedReason", "server", "evidenceCount")) {
            if (HISTORY_PUBLIC_FIELDS.contains(field) && record.containsKey(field)) result.put(field, record.get(field));
        }
        return result;
    }

    private static Map<String, Object> projectEvidence(Map<String, Object> record) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String field : List.of("caseType", "caseId", "id", "description", "images", "createdAt")) {
            if (EVIDENCE_PUBLIC_FIELDS.contains(field) && record.containsKey(field)) result.put(field, record.get(field));
        }
        return result;
    }

    private static boolean equivalent(Map<String, Object> left, Map<String, Object> right, boolean evidence) {
        Set<String> fields = evidence ? EVIDENCE_PUBLIC_FIELDS : HISTORY_PUBLIC_FIELDS;
        Map<String, Object> normalized = new LinkedHashMap<>();
        for (String field : fields) if (left.containsKey(field)) normalized.put(field, left.get(field));
        Map<String, Object> incoming = new LinkedHashMap<>();
        for (String field : fields) if (right.containsKey(field)) incoming.put(field, right.get(field));
        return equivalentValue(normalized, incoming);
    }

    private static boolean equivalentValue(Object left, Object right) {
        if (left instanceof Number leftNumber && right instanceof Number rightNumber) {
            return new BigDecimal(leftNumber.toString()).compareTo(new BigDecimal(rightNumber.toString())) == 0;
        }
        if (left instanceof Map<?, ?> leftMap && right instanceof Map<?, ?> rightMap) {
            if (!leftMap.keySet().equals(rightMap.keySet())) return false;
            for (Object key : leftMap.keySet()) {
                if (!equivalentValue(leftMap.get(key), rightMap.get(key))) return false;
            }
            return true;
        }
        if (left instanceof List<?> leftList && right instanceof List<?> rightList) {
            if (leftList.size() != rightList.size()) return false;
            for (int i = 0; i < leftList.size(); i++) {
                if (!equivalentValue(leftList.get(i), rightList.get(i))) return false;
            }
            return true;
        }
        return Objects.equals(left, right);
    }

    private static SnapshotException conflict(List<String> ids) {
        return new SnapshotException(409, "IMPORT_CONFLICT", "整批预检发现同 type:id 内容冲突，本批未写入任何记录",
                Map.of("conflictingIds", List.copyOf(ids), "inserted", 0, "retrySafe", false));
    }

    private record ImportProgress(int requested, List<String> inserted, List<String> skipped) {
        ImportResult result(String kind, long snapshotAt, String source) {
            return new ImportResult(kind, snapshotAt, source, requested, inserted.size(), skipped.size(),
                    List.copyOf(inserted), List.copyOf(skipped), "snapshot");
        }
    }
}
