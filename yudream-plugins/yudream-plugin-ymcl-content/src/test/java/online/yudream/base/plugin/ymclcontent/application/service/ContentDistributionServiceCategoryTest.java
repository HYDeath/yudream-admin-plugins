package online.yudream.base.plugin.ymclcontent.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.ymclcontent.domain.ContentCategories;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContentDistributionServiceCategoryTest {

    @Test
    void saveWithoutCategoryKeyKeepsExistingCategory() {
        InMemoryStore store = new InMemoryStore();
        ContentDistributionService service = new ContentDistributionService(store);

        Map<String, Object> created = new LinkedHashMap<>();
        created.put("kind", "updates");
        created.put("title", "维护公告");
        created.put("category", "maintenance");
        String id = service.saveRecord(created).id();

        // 启用/停用这类局部保存只回传少数字段，不能把分类清掉
        Map<String, Object> partial = new LinkedHashMap<>();
        partial.put("id", id);
        partial.put("kind", "updates");
        partial.put("title", "维护公告");
        partial.put("enabled", false);
        assertEquals("maintenance", service.saveRecord(partial).category());

        // 显式传空串 = 改成未分类
        Map<String, Object> cleared = new LinkedHashMap<>();
        cleared.put("id", id);
        cleared.put("kind", "updates");
        cleared.put("title", "维护公告");
        cleared.put("category", "");
        assertEquals(ContentCategories.UNCATEGORIZED, service.saveRecord(cleared).category());
    }

    @Test
    void categoryIsNormalizedAndLabeled() {
        InMemoryStore store = new InMemoryStore();
        ContentDistributionService service = new ContentDistributionService(store);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "updates");
        payload.put("title", "活动公告");
        payload.put("category", "  EVENT  ");
        var saved = service.saveRecord(payload);

        assertEquals("event", saved.category());
        assertEquals("活动", saved.categoryLabel());
        assertEquals("event", saved.toPublicRecord().get("category"));
        assertEquals("活动", saved.toPublicRecord().get("categoryLabel"));
    }

    @Test
    void publicRecordAlwaysCarriesCategoryFields() {
        InMemoryStore store = new InMemoryStore();
        ContentDistributionService service = new ContentDistributionService(store);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "updates");
        payload.put("title", "未分类公告");
        var saved = service.saveRecord(payload);

        assertEquals("", saved.toPublicRecord().get("category"));
        assertEquals("", saved.toPublicRecord().get("categoryLabel"));
    }

    @Test
    void listVisibleByKindFiltersByCategory() {
        InMemoryStore store = new InMemoryStore();
        ContentDistributionService service = new ContentDistributionService(store);
        seed(service, "notice", "公告一");
        seed(service, "notice", "公告二");
        seed(service, "event", "活动一");
        seed(service, null, "未分类一");

        assertEquals(4, service.listVisibleByKind("updates").size());
        assertEquals(4, service.listVisibleByKind("updates", "").size());
        assertEquals(2, service.listVisibleByKind("updates", "notice").size());
        assertEquals(1, service.listVisibleByKind("updates", ContentDistributionService.UNCATEGORIZED_FILTER).size());
        assertEquals(0, service.listVisibleByKind("updates", "rule").size());
    }

    @Test
    void listVisibleByKindStillHidesDisabledAndOtherKinds() {
        InMemoryStore store = new InMemoryStore();
        ContentDistributionService service = new ContentDistributionService(store);
        seed(service, "notice", "公告一");

        Map<String, Object> disabled = new LinkedHashMap<>();
        disabled.put("kind", "updates");
        disabled.put("title", "停用公告");
        disabled.put("category", "notice");
        disabled.put("enabled", false);
        service.saveRecord(disabled);

        Map<String, Object> guide = new LinkedHashMap<>();
        guide.put("kind", "guides");
        guide.put("title", "指引");
        guide.put("category", "notice");
        service.saveRecord(guide);

        assertEquals(1, service.listVisibleByKind("updates", "notice").size());
    }

    @Test
    void distinctCategoriesSkipsUncategorizedAndOrdersByWhitelist() {
        InMemoryStore store = new InMemoryStore();
        ContentDistributionService service = new ContentDistributionService(store);
        seed(service, "other", "其他一");
        seed(service, "notice", "公告一");
        seed(service, "notice", "公告二");
        seed(service, "zzz-custom", "自定义");
        seed(service, null, "未分类");

        List<Map<String, Object>> categories = service.distinctCategories("updates");
        List<Object> ids = categories.stream().map(entry -> entry.get("id")).toList();
        assertEquals(List.of("notice", "other", "zzz-custom"), ids);
        assertEquals("公告", categories.get(0).get("title"));
        assertEquals(2, categories.get(0).get("count"));
        assertEquals("zzz-custom", categories.get(2).get("title"));
    }

    @Test
    void listAdminHonorsCategoryFilter() {
        InMemoryStore store = new InMemoryStore();
        ContentDistributionService service = new ContentDistributionService(store);
        seed(service, "notice", "公告一");
        seed(service, "event", "活动一");
        seed(service, null, "未分类一");

        assertEquals(3, ((List<?>) service.listAdmin(null, null, 1, 10).get("records")).size());
        assertEquals(1, ((List<?>) service.listAdmin(null, "notice", 1, 10).get("records")).size());
        assertEquals(1, ((List<?>) service.listAdmin(null, ContentDistributionService.UNCATEGORIZED_FILTER, 1, 10)
                .get("records")).size());
    }

    @Test
    void unknownCategoryFallsBackToId() {
        assertEquals("custom-tag", ContentCategories.labelOf("custom-tag"));
        assertFalse(ContentCategories.isWhitelisted("custom-tag"));
        assertTrue(ContentCategories.isWhitelisted("rule"));
        assertNull(new ContentDistributionService(new InMemoryStore()).findRecord("missing").orElse(null));
    }

    private static void seed(ContentDistributionService service, String category, String title) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "updates");
        payload.put("title", title);
        if (category != null) {
            payload.put("category", category);
        }
        service.saveRecord(payload);
    }

    /** 最小内存 DocumentStore：只实现本用例需要的方法。 */
    private static final class InMemoryStore implements PluginDocumentStore {

        private final Map<String, Map<String, Object>> documents = new LinkedHashMap<>();

        @Override
        public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
            documents.put(id, new LinkedHashMap<>(document));
            return document;
        }

        @Override
        public Optional<Map<String, Object>> findById(String collection, String id) {
            return Optional.ofNullable(documents.get(id));
        }

        @Override
        public List<Map<String, Object>> findAll(String collection, int page, int size) {
            List<Map<String, Object>> all = new ArrayList<>(documents.values());
            int from = Math.max(0, (Math.max(1, page) - 1) * Math.max(1, size));
            if (from >= all.size()) {
                return List.of();
            }
            return all.subList(from, Math.min(all.size(), from + Math.max(1, size)));
        }

        @Override
        public List<Map<String, Object>> findByField(String collection, String field, Object value,
                int page, int size) {
            return findAll(collection, page, size).stream()
                    .filter(document -> value == null ? document.get(field) == null
                            : value.equals(document.get(field)))
                    .toList();
        }

        @Override
        public long count(String collection) {
            return documents.size();
        }

        @Override
        public void delete(String collection, String id) {
            documents.remove(id);
        }
    }
}
