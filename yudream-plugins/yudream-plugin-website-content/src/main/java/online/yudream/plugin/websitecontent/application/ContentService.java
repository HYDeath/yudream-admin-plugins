package online.yudream.plugin.websitecontent.application;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.plugin.websitecontent.domain.ContentException;
import online.yudream.plugin.websitecontent.domain.ContentKind;
import online.yudream.plugin.websitecontent.domain.ContentSchema;
import online.yudream.plugin.websitecontent.infrastructure.ContentRepository;

public final class ContentService {
    private final ContentRepository repository;
    private final ContentSchema schema;

    public ContentService(ContentRepository repository, ContentSchema schema) {
        this.repository = repository;
        this.schema = schema;
    }

    public synchronized List<Map<String, Object>> publicList(ContentKind kind) {
        return repository.all(kind).stream()
                .filter(record -> kind != ContentKind.CHANGELOGS || ChangelogService.isPublished(record))
                .map(record -> kind.project(record, true))
                .sorted(kind.publicOrder()).toList();
    }

    public synchronized Map<String, Object> publicNews(String id) {
        ContentSchema.validateId(id);
        return ContentKind.NEWS.project(repository.find(ContentKind.NEWS, id).orElseThrow(() ->
                new ContentException(404, "NOT_FOUND", "新闻不存在")), true);
    }

    public record Page(List<Map<String, Object>> records, long total, int page, int size) {}

    public synchronized Page adminPage(ContentKind kind, int page, int size) {
        if (page < 1 || size < 1 || size > 100 || (long) (page - 1) * size > Integer.MAX_VALUE) {
            throw new ContentException(400, "INVALID_PAGE", "page 必须为正整数，size 为 1 至 100，分页偏移不可溢出");
        }
        return new Page(repository.page(kind, page, size).stream()
                .map(record -> kind.project(record, false)).toList(), repository.count(kind), page, size);
    }

    public record ImportResult(String kind, int requested, int inserted, int skipped,
                               List<String> insertedIds, List<String> skippedIds, boolean retrySafe) {}

    /**
     * All imports in this plugin instance are serialized. No validation/conflict failure writes anything.
     * SPI has neither transaction nor atomic create: after preflight, storage failures may leave a prefix
     * committed (including an uncertain last save). Never roll back/delete another writer's data.
     * Retry the original batch: equivalent records are skipped, conflicts are never overwritten.
     * Deployment must use a single active plugin writer; SPI cannot provide multi-node insert isolation.
     */
    public synchronized ImportResult importRecords(String body) {
        ContentSchema.ImportBatch batch = schema.parseImport(body);
        ContentKind kind = batch.kind();
        Map<String, Map<String, Object>> unique = new LinkedHashMap<>();
        List<String> skipped = new ArrayList<>();
        for (Map<String, Object> record : batch.records()) {
            String id = (String) record.get("id");
            Map<String, Object> previous = unique.putIfAbsent(id, record);
            if (previous != null) {
                if (!schema.equivalent(kind, previous, record)) throw conflict(List.of(id));
                skipped.add(id);
            }
        }

        List<String> conflicts = new ArrayList<>();
        List<Map<String, Object>> pending = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : unique.entrySet()) {
            var existing = repository.find(kind, entry.getKey());
            if (existing.isEmpty()) pending.add(entry.getValue());
            else if (schema.equivalent(kind, existing.get(), entry.getValue())) skipped.add(entry.getKey());
            else conflicts.add(entry.getKey());
        }
        if (!conflicts.isEmpty()) throw conflict(conflicts);

        List<String> inserted = new ArrayList<>();
        for (int index = 0; index < pending.size(); index++) {
            Map<String, Object> record = pending.get(index);
            String id = (String) record.get("id");
            try {
                var existing = repository.find(kind, id);
                if (existing.isPresent()) {
                    if (!schema.equivalent(kind, existing.get(), record)) {
                        throw new ContentException(409, "WRITE_CONFLICT", "预检后记录发生变化，未覆盖冲突记录",
                                progress(kind, inserted, skipped, pending, index, false));
                    }
                    skipped.add(id);
                } else {
                    repository.insertPrechecked(kind, id, record);
                    inserted.add(id);
                }
            } catch (ContentException conflict) {
                throw conflict;
            } catch (RuntimeException storageFailure) {
                throw new ContentException(503, "IMPORT_PARTIAL_FAILURE",
                        "存储写入失败，可能已部分完成；failedId 的提交状态不确定。可原样重试整批，等价记录跳过，冲突不覆盖",
                        progress(kind, inserted, skipped, pending, index, true));
            }
        }
        return new ImportResult(kind.code(), batch.records().size(), inserted.size(), skipped.size(),
                List.copyOf(inserted), List.copyOf(skipped), true);
    }

    private static ContentException conflict(List<String> ids) {
        return new ContentException(409, "IMPORT_CONFLICT", "整批预检发现同 ID 内容冲突，本批未写入任何记录",
                Map.of("conflictingIds", List.copyOf(ids), "inserted", 0, "retrySafe", false));
    }

    private static Map<String, Object> progress(ContentKind kind, List<String> inserted, List<String> skipped,
                                                List<Map<String, Object>> pending, int index, boolean retrySafe) {
        return Map.of("kind", kind.code(), "inserted", inserted.size(), "skipped", skipped.size(),
                "insertedIds", List.copyOf(inserted), "skippedIds", List.copyOf(skipped),
                "failedId", pending.get(index).get("id"),
                "retryIds", pending.subList(index, pending.size()).stream().map(row -> row.get("id")).toList(),
                "retrySafe", retrySafe);
    }
}
