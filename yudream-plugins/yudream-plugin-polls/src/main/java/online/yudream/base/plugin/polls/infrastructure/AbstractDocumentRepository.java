package online.yudream.base.plugin.polls.infrastructure;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * 文档仓储基类。
 *
 * <p>宿主 {@code findByField} 历史上存在「先分页后过滤」的回归，会造成漏数据；
 * 因此需要按字段筛选的场景统一用 {@code findAll} 按 200/页全量扫描后在内存里过滤。
 * 投票、投提案这类数据量本身不大（一票一份），全量扫描成本可控。</p>
 */
abstract class AbstractDocumentRepository<T> {
    protected static final int SCAN_PAGE_SIZE = 200;

    private final PluginDocumentStore documents;
    private final String collection;

    protected AbstractDocumentRepository(PluginDocumentStore documents, String collection) {
        this.documents = documents;
        this.collection = collection;
    }

    protected PluginDocumentStore documents() {
        return documents;
    }

    public String collection() {
        return collection;
    }

    public void save(String id, T value, Function<T, Map<String, Object>> mapper) {
        documents.save(collection, id, mapper.apply(value));
    }

    public Optional<Map<String, Object>> findDoc(String id) {
        return documents.findById(collection, id);
    }

    public void delete(String id) {
        documents.delete(collection, id);
    }

    protected List<Map<String, Object>> scanAllDocs() {
        List<Map<String, Object>> all = new ArrayList<>();
        int page = 1;
        while (true) {
            List<Map<String, Object>> batch = documents.findAll(collection, page, SCAN_PAGE_SIZE);
            if (batch == null || batch.isEmpty()) {
                break;
            }
            all.addAll(batch);
            if (batch.size() < SCAN_PAGE_SIZE) {
                break;
            }
            page++;
        }
        return all;
    }
}
