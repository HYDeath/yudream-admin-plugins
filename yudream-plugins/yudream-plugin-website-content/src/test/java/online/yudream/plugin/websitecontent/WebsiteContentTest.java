package online.yudream.plugin.websitecontent;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import online.yudream.base.plugin.spi.annotation.PluginFrontend;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.annotation.PluginMenu;
import online.yudream.base.plugin.spi.annotation.PluginPermissions;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.websitecontent.application.ContentService;
import online.yudream.plugin.websitecontent.bootstrap.WebsiteContentPlugin;
import online.yudream.plugin.websitecontent.domain.ContentKind;
import online.yudream.plugin.websitecontent.domain.ContentSchema;
import online.yudream.plugin.websitecontent.infrastructure.ContentRepository;
import online.yudream.plugin.websitecontent.interfaces.controller.AdminContentController;
import online.yudream.plugin.websitecontent.interfaces.controller.PublicContentController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class WebsiteContentTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FakeDocumentStore store = new FakeDocumentStore();
    private final ContentService service = new ContentService(new ContentRepository(store), new ContentSchema());
    private final PublicContentController publicApi = new PublicContentController(service);
    private final AdminContentController admin = new AdminContentController(service);

    private PluginHttpRequest request(String method, String path, Map<String, List<String>> query, String body) {
        return new PluginHttpRequest(method, path, Map.of(), query, body, null);
    }

    private PluginHttpResponse importBatch(String kind, List<Map<String, Object>> records) throws Exception {
        return post(json.writeValueAsString(Map.of("kind", kind, "publish", true, "records", records)));
    }

    private PluginHttpResponse post(String body) {
        return admin.importRecords(request("POST", "/admin/import", Map.of(), body));
    }

    private PluginHttpResponse list(String kind, Map<String, List<String>> query) {
        return admin.list(request("GET", "/api/plugins/website-content/admin/content/" + kind, query, null));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> error(PluginHttpResponse response) {
        Map<String, Object> envelope = assertInstanceOf(Map.class, response.body());
        assertFalse(response.wrapped(), "错误响应不得再被宿主包成 code=200");
        assertEquals(response.status(), envelope.get("code"));
        Map<String, Object> data = (Map<String, Object>) envelope.get("data");
        assertEquals(data.get("message"), envelope.get("message"));
        assertInstanceOf(String.class, envelope.get("timestamp"));
        return data;
    }

    private static PluginHttpResponse guarded(java.util.function.Supplier<PluginHttpResponse> action) throws Exception {
        var guard = Class.forName("online.yudream.plugin.websitecontent.interfaces.controller.HttpSupport")
                .getDeclaredMethod("guard", java.util.function.Supplier.class);
        guard.setAccessible(true);
        return (PluginHttpResponse) guard.invoke(null, action);
    }

    private static PluginHttpResponse lotteryRequest(String method, String path, String body,
                                                      online.yudream.plugin.websitecontent.interfaces.controller.LotteryController api) {
        var r = new PluginHttpRequest(method, path, Map.of(), Map.of(), body, null);
        return path.endsWith("/enter") ? api.enter(r) : api.create(r);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> details(PluginHttpResponse response) {
        return (Map<String, Object>) error(response).get("details");
    }

    private static Map<String, Object> news(String id, String title) {
        return Map.of("id", id, "title", title, "content", "# Markdown\n原样保留");
    }

    private static ContentService.ImportResult imported(PluginHttpResponse response) {
        assertEquals(200, response.status(), () -> String.valueOf(response.body()));
        assertTrue(response.wrapped());
        return (ContentService.ImportResult) response.body();
    }

    @Test
    void metadataPermissionsAndAnonymousAnnotations() {
        PluginSpec spec = WebsiteContentPlugin.class.getAnnotation(PluginSpec.class);
        assertEquals("website-content", spec.code());
        assertEquals("0.3.4", spec.version());
        var permissions = WebsiteContentPlugin.class.getAnnotation(PluginPermissions.class).value();
        assertEquals(1, permissions.length);
        assertEquals("plugin:website-content:manage", permissions[0].code());
        assertNotNull(WebsiteContentPlugin.class.getAnnotation(PluginFrontend.class));
        assertNull(WebsiteContentPlugin.class.getAnnotation(PluginMenu.class));
        int publicCount = 0;
        for (var method : PublicContentController.class.getDeclaredMethods()) {
            var endpoint = method.getAnnotation(PluginHttpEndpoint.class);
            if (endpoint == null) continue;
            publicCount++;
            assertEquals("GET", endpoint.method());
            assertEquals("", endpoint.permission());
            assertTrue(endpoint.path().startsWith("/public/"));
            assertTrue(endpoint.wrapResult());
        }
        assertEquals(5, publicCount);
        int adminCount = 0;
        for (var method : AdminContentController.class.getDeclaredMethods()) {
            var endpoint = method.getAnnotation(PluginHttpEndpoint.class);
            if (endpoint == null) continue;
            adminCount++;
            assertEquals(WebsiteContentPlugin.MANAGE, endpoint.permission());
            assertTrue(endpoint.path().startsWith("/admin/"));
        }
        assertEquals(2, adminCount);
    }

    @Test
    void onEnableOnlyRegistersControllersWithoutStorageIo() {
        List<Object> controllers = new ArrayList<>();
        List<Object> extensions = new ArrayList<>();
        List<AutoCloseable> hooks = new ArrayList<>();
        PluginContext context = (PluginContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PluginContext.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "documents" -> store;
                    case "onDispose" -> { hooks.add((AutoCloseable) args[0]); yield null; }
                    case "registerHttpController" -> { controllers.add(args[0]); yield null; }
                    case "registerExtension" -> { extensions.add(args[1]); yield null; }
                    default -> throw new AssertionError("Unexpected host capability: " + method.getName());
                });
        new WebsiteContentPlugin().onEnable(context);
        assertEquals(4, controllers.size());
        assertInstanceOf(PublicContentController.class, controllers.getFirst());
        assertInstanceOf(AdminContentController.class, controllers.get(1));
        assertInstanceOf(online.yudream.plugin.websitecontent.interfaces.controller.ChangelogAdminController.class, controllers.get(2));
        assertInstanceOf(online.yudream.plugin.websitecontent.interfaces.controller.LotteryController.class, controllers.getLast());
        assertEquals(1, extensions.size());
        assertInstanceOf(online.yudream.plugin.websitecontent.infrastructure.launcher.WebsiteContentYmclContributionProvider.class,
                extensions.getFirst());
        assertEquals(1, hooks.size());
        assertDoesNotThrow(() -> hooks.getFirst().close());
        assertEquals(0, store.reads);
        assertEquals(0, store.saves);
    }

    @ParameterizedTest
    @ValueSource(strings = {"news", "changelogs", "milestones", "todo-logs"})
    void anonymousResponsesArePositiveAllowlistProjections(String code) throws Exception {
        Map<String, Object> record = new LinkedHashMap<>(Map.of("id", "9007199254740993", "title", "测试"));
        if (code.equals("changelogs")) {
            record.put("version", "1.0");
            record.put("items_json", "[ {\"type\":\"新增\", \"text\":\"**保持原文**\"} ]");
            record.put("notify_game", 1);
            record.put("notify_seq", 7);
        }
        imported(importBatch(code, List.of(record)));
        ContentKind kind = ContentKind.parse(code);
        assertTrue(store.collections.containsKey(kind.collection()));
        Map<String, Object> enriched = store.collections.get(kind.collection()).get("9007199254740993");
        enriched.put("notify_game", 1);
        enriched.put("notify_seq", 99);
        enriched.put("_id", "host-id");
        enriched.put("_createdAt", "host-time");
        enriched.put("secret", "private");
        enriched.put("constructor", "reserved");
        PluginHttpRequest anonymous = request("GET", "/public/" + code, Map.of(), null);
        PluginHttpResponse response = switch (kind) {
            case NEWS -> publicApi.news(anonymous);
            case CHANGELOGS -> publicApi.changelogs(anonymous);
            case MILESTONES -> publicApi.milestones(anonymous);
            case TODO_LOGS -> publicApi.todoLogs(anonymous);
        };
        assertEquals(200, response.status());
        assertTrue(response.wrapped());
        assertTrue(response.contentType().startsWith("application/json"));
        List<?> rows = assertInstanceOf(List.class, response.body());
        Map<?, ?> output = assertInstanceOf(Map.class, rows.getFirst());
        assertEquals("9007199254740993", output.get("id"));
        for (String forbidden : Set.of("notify_game", "notify_seq", "_id", "_createdAt", "secret", "constructor", "items", "success", "published")) {
            assertFalse(output.containsKey(forbidden), forbidden);
        }
        assertTrue(kind.fields().containsAll(output.keySet()));
        if (kind == ContentKind.CHANGELOGS) assertEquals(record.get("items_json"), output.get("items_json"));
        if (kind == ContentKind.NEWS) {
            PluginHttpResponse detail = publicApi.newsDetail(request("GET",
                    "/api/plugins/website-content/public/news/9007199254740993", Map.of(), null));
            assertEquals(output, detail.body());
        }
    }

    @Test
    void detailNotFoundAndInvalidId() {
        assertEquals(404, publicApi.newsDetail(request("GET", "/public/news/123", Map.of(), null)).status());
        assertEquals(400, publicApi.newsDetail(request("GET", "/public/news/%2F", Map.of(), null)).status());
        assertEquals(400, publicApi.newsDetail(request("GET", "/public/news/constructor", Map.of(), null)).status());
    }

    @Test
    void preservesMarkdownAndStoresLongIdAsString() {
        String markdown = "# 标题\n<script>alert(1)</script>\n[link](javascript:alert(1))\n```html\n<b>text</b>\n```";
        String body = "{\"kind\":\"news\",\"publish\":true,\"records\":[{\"id\":9223372036854775808,\"title\":\"标题\",\"content\":"
                + assertDoesNotThrow(() -> json.writeValueAsString(markdown)) + "}]}";
        imported(post(body));
        Map<String, Object> stored = store.findById("news", "9223372036854775808").orElseThrow();
        assertEquals("9223372036854775808", stored.get("id"));
        assertEquals(markdown, stored.get("content"));
        assertFalse(stored.containsKey("published"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ",\"publish\":false", ",\"publish\":\"true\"", ",\"publish\":1", ",\"publish\":null"})
    void requiresExplicitBooleanPublish(String publish) {
        PluginHttpResponse response = post("{\"kind\":\"news\"" + publish + ",\"records\":[{\"id\":\"1\",\"title\":\"x\"}]}");
        assertEquals(400, response.status());
        assertEquals(0, store.saves);
        assertEquals(0, store.reads);
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown", "todo_logs", "NEWS", "../news", "constructor", ""})
    void invalidKindNeverAccessesStorage(String kind) throws Exception {
        assertEquals(400, importBatch(kind, List.of(news("1", "x"))).status());
        assertEquals(400, list(kind, Map.of()).status());
        assertEquals(0, store.reads);
        assertEquals(0, store.saves);
    }

    @Test
    void validatesEntireBatchBeforeAnyReadsOrWrites() throws Exception {
        Map<String, Object> invalid = new LinkedHashMap<>(news("2", "later"));
        invalid.put("_id", "forged");
        assertEquals(400, importBatch("news", List.of(news("1", "valid first"), invalid)).status());
        assertEquals(0, store.saves);
        assertEquals(0, store.reads);
    }

    @Test
    void preflightsAllExistingConflictsBeforeWritingAndNeverOverwrites() throws Exception {
        imported(importBatch("news", List.of(news("2", "original"))));
        PluginHttpResponse conflict = importBatch("news", List.of(news("1", "new"), news("2", "changed")));
        assertEquals(409, conflict.status());
        assertEquals(List.of("2"), details(conflict).get("conflictingIds"));
        assertEquals(1, store.saves);
        assertTrue(store.findById("news", "1").isEmpty());
        assertEquals("original", store.findById("news", "2").orElseThrow().get("title"));
    }

    @Test
    void skipsEquivalentExistingAndInBatchDuplicates() throws Exception {
        store.seed("news", "1", Map.of("id", 1L, "title", "x", "is_pinned", true, "_id", "host", "_updatedAt", "time"));
        Map<String, Object> equivalent = Map.of("id", "1", "title", "x", "is_pinned", 1);
        ContentService.ImportResult result = imported(importBatch("news", List.of(equivalent, news("2", "new"), news("2", "new"))));
        assertEquals(3, result.requested());
        assertEquals(1, result.inserted());
        assertEquals(2, result.skipped());
        assertEquals(List.of("2"), result.insertedIds());
        assertEquals(1, store.saves);
        ContentService.ImportResult retry = imported(importBatch("news", List.of(equivalent, news("2", "new"))));
        assertEquals(0, retry.inserted());
        assertEquals(2, retry.skipped());
        assertEquals(1, store.saves);
    }

    @Test
    void conflictingDuplicatesInSameBatchWriteNothing() throws Exception {
        assertEquals(409, importBatch("news", List.of(news("1", "a"), news("1", "b"))).status());
        assertEquals(0, store.saves);
    }

    @Test
    void equivalentJsonFormattingIsSkippedButInternalChangesConflict() throws Exception {
        Map<String, Object> original = new LinkedHashMap<>(Map.of("id", "1", "title", "v", "version", "1",
                "items_json", "[{\"type\":\"修复\",\"text\":\"x\"}]", "notify_game", 0, "notify_seq", 1));
        imported(importBatch("changelogs", List.of(original)));
        Map<String, Object> equivalent = new LinkedHashMap<>(original);
        equivalent.put("items_json", "[ { \"text\": \"x\", \"type\": \"修复\" } ]");
        assertEquals(1, imported(importBatch("changelogs", List.of(equivalent))).skipped());
        equivalent.put("notify_seq", 2);
        assertEquals(409, importBatch("changelogs", List.of(equivalent)).status());
        assertEquals(1, store.saves);
        var page = (ContentService.Page) list("changelogs", Map.of()).body();
        assertEquals(1, page.records().getFirst().get("notify_seq"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void partialStorageFailureIsExplicitAndWholeBatchRetrySafe(boolean commitBeforeFailure) throws Exception {
        store.failSave = 2;
        store.commitBeforeFailure = commitBeforeFailure;
        List<Map<String, Object>> records = List.of(news("1", "one"), news("2", "two"), news("3", "three"));
        PluginHttpResponse failed = importBatch("news", records);
        assertEquals(503, failed.status());
        assertEquals("IMPORT_PARTIAL_FAILURE", error(failed).get("code"));
        assertEquals(List.of("1"), details(failed).get("insertedIds"));
        assertEquals("2", details(failed).get("failedId"));
        assertEquals(List.of("2", "3"), details(failed).get("retryIds"));
        assertEquals(true, details(failed).get("retrySafe"));
        assertFalse(failed.body().toString().contains("private storage error"));
        store.failSave = -1;
        var retry = imported(importBatch("news", records));
        assertEquals(commitBeforeFailure ? 1 : 2, retry.inserted());
        assertEquals(commitBeforeFailure ? 2 : 1, retry.skipped());
        assertEquals(3, store.count("news"));
    }

    @Test
    void concurrentConflictingImportsCannotOverwriteWithinPluginInstance() throws Exception {
        String a = json.writeValueAsString(Map.of("kind", "news", "publish", true, "records", List.of(news("1", "a"))));
        String b = json.writeValueAsString(Map.of("kind", "news", "publish", true, "records", List.of(news("1", "b"))));
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<PluginHttpResponse>> results = executor.invokeAll(List.<Callable<PluginHttpResponse>>of(() -> post(a), () -> post(b)));
            List<Integer> statuses = new ArrayList<>();
            for (Future<PluginHttpResponse> result : results) statuses.add(result.get().status());
            assertEquals(List.of(200, 409), statuses.stream().sorted().toList());
        }
        assertEquals(1, store.saves);
    }

    @Test
    void adminUsesServerSidePageAndTotalAndCapsSizeAt100() {
        for (int i = 1; i <= 205; i++) store.seed("news", Integer.toString(i), news(Integer.toString(i), "n"));
        PluginHttpResponse response = list("news", Map.of("page", List.of("2"), "size", List.of("1000")));
        assertEquals(200, response.status());
        ContentService.Page page = (ContentService.Page) response.body();
        assertEquals(205, page.total());
        assertEquals(100, page.size());
        assertEquals(2, page.page());
        assertEquals(100, page.records().size());
        assertEquals("101", page.records().getFirst().get("id"));
        assertEquals(List.of(List.of("news", 2, 100)), store.pageCalls);
        var last = (ContentService.Page) list("news", Map.of("page", List.of("3"), "size", List.of("100"))).body();
        assertEquals(5, last.records().size());
        var empty = (ContentService.Page) list("news", Map.of("page", List.of("4"), "size", List.of("100"))).body();
        assertTrue(empty.records().isEmpty());
        assertEquals(205, empty.total());
        var defaults = (ContentService.Page) list("news", Map.of()).body();
        assertEquals(1, defaults.page());
        assertEquals(20, defaults.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.5", "abc", "", "2147483648"})
    void rejectsInvalidPagination(String value) {
        assertEquals(400, list("news", Map.of("page", List.of(value))).status());
        assertEquals(400, list("news", Map.of("size", List.of(value))).status());
        assertEquals(0, store.reads);
    }

    @Test
    void rejectsDuplicateQueryAndOverflowOffset() {
        assertEquals(400, list("news", Map.of("page", List.of("1", "2"))).status());
        assertEquals(400, list("news", Map.of("page", List.of("2147483647"), "size", List.of("100"))).status());
        assertEquals(0, store.reads);
    }

    @Test
    void publicListsScanAllPagesAndUseLegacySortIncludingNumericStringIds() {
        for (int i = 1; i <= 205; i++) {
            store.seed("news", Integer.toString(i), Map.of("id", Integer.toString(i), "title", "n", "date", "2026-01-01", "is_pinned", 0));
        }
        store.seed("news", "1", Map.of("id", "1", "title", "pinned", "date", "2020-01-01", "is_pinned", 1));
        List<Map<String, Object>> news = service.publicList(ContentKind.NEWS);
        assertEquals(205, news.size());
        assertEquals("1", news.getFirst().get("id"));
        assertEquals("205", news.get(1).get("id"));
        assertEquals("10", news.get(196).get("id"));
        assertEquals(List.of(List.of("news", 1, 100), List.of("news", 2, 100), List.of("news", 3, 100)), store.pageCalls);
        for (ContentKind kind : List.of(ContentKind.CHANGELOGS, ContentKind.MILESTONES, ContentKind.TODO_LOGS)) {
            store.seed(kind.collection(), "1", Map.of("id", "1", "title", "top", "sort_order", 2));
            store.seed(kind.collection(), "2", Map.of("id", "2", "title", "bottom", "sort_order", 1));
            assertEquals("1", service.publicList(kind).getFirst().get("id"));
        }
    }

    @Test
    void batchSizeLimitIs200() throws Exception {
        List<Map<String, Object>> records = IntStream.rangeClosed(1, 200).mapToObj(i -> news(Integer.toString(i), "x")).toList();
        assertEquals(200, imported(importBatch("news", records)).inserted());
        var tooMany = new ArrayList<>(records);
        tooMany.add(news("201", "x"));
        assertEquals(400, importBatch("news", tooMany).status());
        assertEquals(400, importBatch("news", List.of()).status());
        assertEquals(200, store.saves);
    }

    static Stream<String> invalidRecords() {
        return Stream.of(
                "{\"id\":true,\"title\":\"x\"}", "{\"id\":1.1,\"title\":\"x\"}",
                "{\"id\":\"../x\",\"title\":\"x\"}", "{\"id\":\"constructor\",\"title\":\"x\"}",
                "{\"id\":\"1\"}", "{\"id\":\"1\",\"title\":null}", "{\"id\":\"1\",\"title\":\"  \"}",
                "{\"id\":\"1\",\"title\":12}", "{\"id\":\"1\",\"title\":{\"text\":\"x\"}}",
                "{\"id\":\"1\",\"title\":\"x\",\"is_pinned\":2}",
                "{\"id\":\"1\",\"title\":\"x\",\"is_pinned\":\"1\"}",
                "{\"id\":\"1\",\"title\":\"x\",\"date\":\"2026-02-30\"}",
                "{\"id\":\"1\",\"title\":\"x\",\"date\":1}",
                "{\"id\":\"1\",\"title\":\"x\",\"tag_color\":\"url(javascript:x)\"}",
                "{\"id\":\"1\",\"title\":\"x\",\"published\":false}",
                "{\"id\":\"1\",\"title\":\"x\",\"__proto__\":{}}",
                "{\"id\":\"1\",\"title\":\"x\",\"prototype\":{}}",
                "{\"id\":\"1\",\"title\":\"x\",\"constructor\":{}}",
                "{\"id\":\"1\",\"title\":\"x\",\"_createdAt\":\"fake\"}",
                "{\"id\":\"1\",\"title\":\"x\",\"notify_game\":1}",
                "{\"id\":\"1\",\"title\":\"x\",\"content\":\"\\u0000\"}",
                "{\"id\":\"1\",\"title\":\"" + "x".repeat(256) + "\"}",
                "{\"id\":\"" + "x".repeat(129) + "\",\"title\":\"x\"}",
                "{\"id\":\"1\",\"title\":\"x\",\"content\":\"" + "x".repeat(65536) + "\"}",
                "{\"id\":\"1\",\"title\":\"x\",\"title\":\"y\"}", "null", "[]");
    }

    @ParameterizedTest
    @MethodSource("invalidRecords")
    void validatesFieldsTypesLengthsAndReservedKeys(String record) {
        assertEquals(400, post("{\"kind\":\"news\",\"publish\":true,\"records\":[" + record + "]}").status());
        assertEquals(0, store.saves);
        assertEquals(0, store.reads);
    }

    @Test
    void strictRequestAndChangelogItemValidation() throws Exception {
        for (String invalid : List.of("null", "[]", "{", "{}", "{\"kind\":\"news\",\"kind\":\"news\"}",
                "{\"kind\":\"news\",\"publish\":true,\"records\":[]}",
                "{\"kind\":\"news\",\"publish\":true,\"records\":[{\"id\":\"1\",\"title\":\"x\"}],\"__proto__\":{}}",
                "{\"kind\":\"news\",\"publish\":true,\"records\":[{\"id\":\"1\",\"title\":\"x\"}]} {}")) {
            assertEquals(400, post(invalid).status(), invalid);
        }
        for (String items : List.of("{}", "not JSON", "[{\"type\":\"x\",\"text\":\"y\",\"__proto__\":{}}]",
                "[{\"text\":\"x\"}]", "[{\"type\":\"x\",\"text\":123}]")) {
            assertEquals(400, importBatch("changelogs", List.of(Map.of("id", "1", "title", "x", "version", "v", "items_json", items))).status());
        }
        assertEquals(400, importBatch("changelogs", List.of(Map.of("id", "1", "title", "x"))).status());
        assertEquals(400, importBatch("changelogs", List.of(Map.of("id", "1", "title", "x", "version", "v", "notify_seq", -1))).status());
        assertEquals(400, importBatch("milestones", List.of(Map.of("id", "1", "title", "x", "sort_order", 1.5))).status());
        assertEquals(400, importBatch("todo-logs", List.of(Map.of("id", "1", "title", "x", "status", "executable"))).status());
        assertEquals(0, store.saves);
    }

    @Test
    void malformedDeclaredStoredValuesAreConflictsNotSilentlyIgnored() throws Exception {
        Map<String, Object> stored = new LinkedHashMap<>(news("1", "x"));
        stored.put("date", Map.of("unexpected", "nested"));
        store.seed("news", "1", stored);
        assertEquals(409, importBatch("news", List.of(news("1", "x"))).status());
        assertEquals(0, store.saves);
    }

    @Test
    void errorsUseHostEnvelopeWithHttpStatusAsOuterCode() throws Exception {
        var ineligible = guarded(() -> { throw new online.yudream.plugin.websitecontent.domain.ContentException(409, "INELIGIBLE", "需要进服满 3 天"); });
        assertEquals(409, ineligible.status());
        assertEquals("INELIGIBLE", error(ineligible).get("code"));
        assertEquals("需要进服满 3 天", ((Map<?, ?>) ineligible.body()).get("message"));

        var receipt = guarded(() -> { throw new online.yudream.plugin.websitecontent.domain.ContentException(409, "INVALID", "发奖状态已变化"); });
        assertEquals(409, receipt.status());
        assertEquals("INVALID", error(receipt).get("code"));

        var api = new online.yudream.plugin.websitecontent.interfaces.controller.LotteryController(
                new online.yudream.plugin.websitecontent.application.LotteryService((s, p, f, t) -> 0L), List::of);
        var badCreate = lotteryRequest("POST", "/api/plugins/website-content/admin/lotteries", "{\"title\":\"\"}", api);
        assertEquals(400, badCreate.status());
        assertEquals("INVALID", error(badCreate).get("code"));
        assertEquals("请检查字段 title", ((Map<?, ?>) badCreate.body()).get("message"));

        var anonymous = lotteryRequest("POST", "/api/plugins/website-content/me/lotteries/00000000-0000-0000-0000-000000000000/enter", "", api);
        assertEquals(401, anonymous.status());
        assertEquals("LOGIN", error(anonymous).get("code"));

        var success = guarded(() -> PluginHttpResponse.ok(Map.of("ok", true)));
        assertTrue(success.wrapped());
        assertEquals(200, success.status());
    }

    @Test
    void storageReadFailureInPreflightDoesNotWrite() throws Exception {
        store.failFind = 2;
        PluginHttpResponse result = importBatch("news", List.of(news("1", "a"), news("2", "b")));
        assertEquals(503, result.status());
        assertEquals("STORAGE_UNAVAILABLE", error(result).get("code"));
        assertEquals(0, store.saves);
        assertFalse(result.body().toString().contains("private read error"));
    }

    @Test
    void recheckFailureAfterFirstWriteReturnsPartialProgress() throws Exception {
        store.failFind = 4;
        PluginHttpResponse result = importBatch("news", List.of(news("1", "a"), news("2", "b")));
        assertEquals(503, result.status());
        assertEquals("IMPORT_PARTIAL_FAILURE", error(result).get("code"));
        assertEquals(List.of("1"), details(result).get("insertedIds"));
        assertEquals(List.of("2"), details(result).get("retryIds"));
        assertEquals(1, store.saves);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rechecksAfterPreflightWithoutOverwritingOtherWriter(boolean equivalent) throws Exception {
        store.mutateOnFind = 4;
        store.mutation = () -> store.seed("news", "2", news("2", equivalent ? "b" : "other writer"));
        PluginHttpResponse result = importBatch("news", List.of(news("1", "a"), news("2", "b")));
        if (equivalent) {
            assertEquals(1, imported(result).skipped());
        } else {
            assertEquals(409, result.status());
            assertEquals("WRITE_CONFLICT", error(result).get("code"));
            assertEquals(List.of("1"), details(result).get("insertedIds"));
            assertEquals("other writer", store.findById("news", "2").orElseThrow().get("title"));
        }
        assertEquals(1, store.saves);
    }

    @Test
    void nullableOptionalFieldsAndDateFormatsRoundTrip() throws Exception {
        Map<String, Object> row = new LinkedHashMap<>(news("1", "日期"));
        row.put("date", "2026-11-08");
        row.put("tag_color", null);
        imported(importBatch("news", List.of(row)));
        assertEquals(row, service.publicNews("1"));
        imported(importBatch("milestones", List.of(Map.of("id", "1", "title", "ISO", "created_at", "2026-11-08T10:00:00.000Z"))));
        imported(importBatch("todo-logs", List.of(Map.of("id", "1", "title", "SQL", "created_at", "2026-11-08 10:00:00", "status", "doing"))));
    }
}
