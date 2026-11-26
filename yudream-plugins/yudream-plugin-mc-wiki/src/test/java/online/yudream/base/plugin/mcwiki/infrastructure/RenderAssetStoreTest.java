package online.yudream.base.plugin.mcwiki.infrastructure;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import online.yudream.base.plugin.mcwiki.application.JobService;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RenderAssetStoreTest {
    private final Map<String,byte[]> storage=new HashMap<>();
    /** 模拟文件库写入失败（磁盘满、权限等），用于验证写文件阶段不重试。 */
    private boolean failWrites;
    private final PluginFileStore files=new PluginFileStore() {
        @Override public String put(String key,InputStream in,long length,String contentType){if(failWrites)throw new IllegalStateException("磁盘已满");try{storage.put(key,in.readAllBytes());}catch(Exception ex){throw new RuntimeException(ex);}return key;}
        @Override public PluginStoredFile get(String key){byte[] data=storage.get(key);return data==null?null:new PluginStoredFile(key,"image/png",(long)data.length,new ByteArrayInputStream(data));}
        @Override public void delete(String key){storage.remove(key);}
    };
    private final Map<String,Map<String,Map<String,Object>>> collections=new ConcurrentHashMap<>();
    private final PluginDocumentStore documents=new PluginDocumentStore() {
        public Map<String,Object> save(String collection,String id,Map<String,Object> document){Map<String,Object> copy=new HashMap<>(document);copy.put("id",id);collections.computeIfAbsent(collection,k->new ConcurrentHashMap<>()).put(id,copy);return copy;}
        public Optional<Map<String,Object>> findById(String collection,String id){return Optional.ofNullable(collections.getOrDefault(collection,Map.of()).get(id));}
        public List<Map<String,Object>> findAll(String collection,int page,int size){List<Map<String,Object>> docs=collections.getOrDefault(collection,Map.of()).values().stream().sorted(Comparator.comparing(d->String.valueOf(d.get("id")))).toList();int from=Math.min((Math.max(page,1)-1)*Math.max(size,1),docs.size());return new ArrayList<>(docs.subList(from,Math.min(from+Math.max(size,1),docs.size())));}
        public List<Map<String,Object>> findByField(String collection,String field,Object value,int page,int size){List<Map<String,Object>> docs=collections.getOrDefault(collection,Map.of()).values().stream().filter(d->java.util.Objects.equals(d.get(field),value)).sorted(Comparator.comparing(d->String.valueOf(d.get("id")))).toList();int from=Math.min((Math.max(page,1)-1)*Math.max(size,1),docs.size());return new ArrayList<>(docs.subList(from,Math.min(from+Math.max(size,1),docs.size())));}
        public long count(String collection){return collections.getOrDefault(collection,Map.of()).size();}
        public void delete(String collection,String id){collections.getOrDefault(collection,Map.of()).remove(id);}
    };

    @Test void updateStoresRendersAndMetaFromZipball() throws Exception {
        byte[] zip=zipball("abc1234",Map.of("item-assets/APPLE.png",new byte[]{1},"entity-assets/flat/ZOMBIE.png",new byte[]{2},"entity-assets/isometric/ZOMBIE.png",new byte[]{3}),
                "# Renders\nLast updated: Minecraft <!--MC TOKEN-->26.3 Snapshot 7<!--MC TOKEN-->\n");
        RenderAssetStore store=new RenderAssetStore(files,documents,(url,timeout)->zip,List::of,RenderAssetStoreTest::noSleep);
        new JobService(documents,Runnable::run,(v,c)->store.update(c)).create(RenderAssetStore.JOB_VERSION);
        assertArrayEquals(new byte[]{1},store.render("minecraft:apple","item").orElseThrow());
        assertArrayEquals(new byte[]{3},store.render("minecraft:zombie","entity").orElseThrow(),"生物必须优先等轴渲染");
        RenderAssetStore.Meta meta=store.meta().orElseThrow();
        assertEquals("abc1234",meta.commit());
        assertEquals("26.3 Snapshot 7",meta.gameVersion());
        assertEquals(1,meta.items()); assertEquals(1,meta.entitiesFlat()); assertEquals(1,meta.entitiesIsometric());
    }

    @Test void entityFallsBackToFlatWhenIsometricMissing() throws Exception {
        byte[] zip=zipball("def5678",Map.of("entity-assets/flat/COW.png",new byte[]{9}),"readme");
        RenderAssetStore store=new RenderAssetStore(files,documents,(url,timeout)->zip,List::of,RenderAssetStoreTest::noSleep);
        new JobService(documents,Runnable::run,(v,c)->store.update(c)).create(RenderAssetStore.JOB_VERSION);
        assertArrayEquals(new byte[]{9},store.render("minecraft:cow","entity").orElseThrow());
    }

    @Test void updateCleansUpDelistedRenders() throws Exception {
        byte[] first=zipball("aaa0001",Map.of("item-assets/APPLE.png",new byte[]{1},"item-assets/STONE.png",new byte[]{2}),"readme");
        RenderAssetStore store=new RenderAssetStore(files,documents,(url,timeout)->first,List::of,RenderAssetStoreTest::noSleep);
        new JobService(documents,Runnable::run,(v,c)->store.update(c)).create(RenderAssetStore.JOB_VERSION);
        assertTrue(store.render("minecraft:stone","item").isPresent());
        byte[] secondZip=zipball("bbb0002",Map.of("item-assets/APPLE.png",new byte[]{1}),"readme");
        RenderAssetStore second=new RenderAssetStore(files,documents,(url,timeout)->secondZip,List::of,RenderAssetStoreTest::noSleep);
        new JobService(documents,Runnable::run,(v,c)->second.update(c)).create(RenderAssetStore.JOB_VERSION);
        assertTrue(second.render("minecraft:apple","item").isPresent());
        assertTrue(second.render("minecraft:stone","item").isEmpty(),"下架的渲染图必须被清理");
    }

    @Test void hasRenderFollowsMetaIndexAndFallbacks() throws Exception {
        byte[] zip=zipball("ccc0003",Map.of("item-assets/APPLE.png",new byte[]{1},"item-assets/HANGING_SIGN.png",new byte[]{4},"entity-assets/flat/COW.png",new byte[]{2}),"readme");
        RenderAssetStore store=new RenderAssetStore(files,documents,(url,timeout)->zip,List::of,RenderAssetStoreTest::noSleep);
        assertFalse(store.hasRender("minecraft:apple","item"),"渲染资产未一键更新时恒为 false");
        new JobService(documents,Runnable::run,(v,c)->store.update(c)).create(RenderAssetStore.JOB_VERSION);
        assertTrue(store.hasRender("minecraft:apple","item"));
        assertTrue(store.hasRender("minecraft:cow","entity"));
        assertFalse(store.hasRender("minecraft:zombie","entity"),"没有任何形态渲染的生物不覆盖");
        assertTrue(store.hasRender("minecraft:wall_hanging_sign","item"),"WALL_ 变种回退本体物品");
        assertFalse(store.hasRender("minecraft:potted_oak_sapling","item"),"POTTED_ 本体无图时不覆盖");
    }

    @Test void renderNameMapsIdsAndLegacyAliases() {
        RenderAssetStore store=new RenderAssetStore(files,documents,(url,timeout)->new byte[0],List::of,RenderAssetStoreTest::noSleep);
        assertEquals("ACACIA_BOAT",store.renderName("minecraft:acacia_boat"));
        assertEquals("SHORT_GRASS",store.renderName("minecraft:short_grass"));
        assertEquals("STONE",store.renderName("stone"),"无命名空间 id 也要可用");
        assertEquals("WHITE_WOOL",store.renderName("minecraft:wool"),"1.12.2 旧 id 走别名映射");
        assertEquals("CRAFTING_TABLE",store.renderName("minecraft:workbench"));
        assertEquals("OAK_BOAT",store.renderName("minecraft:boat"));
        assertEquals("IRON_CHAIN",store.renderName("minecraft:chain"),"新版本把 chain 重命名为 iron_chain，渲染库跟随最新命名");
        assertEquals("REDSTONE",store.renderName("minecraft:redstone_wire"),"方块形态回退到物品形态");
    }

    @Test void assetDownloadUsesLongTimeoutWhileSmallFilesKeepDefault() {
        assertEquals(java.time.Duration.ofMinutes(10), RenderAssetStore.ASSET_TIMEOUT, "资产包约 17.9MB，慢链路需要 10 分钟量级超时");
        assertEquals(java.time.Duration.ofSeconds(30), MojangClient.DEFAULT_TIMEOUT, "小文件默认超时保持 30 秒");
        java.util.concurrent.atomic.AtomicReference<java.time.Duration> seen = new java.util.concurrent.atomic.AtomicReference<>();
        byte[] zip = safeZipball();
        RenderAssetStore store = new RenderAssetStore(files, documents, (url, timeout) -> { seen.set(timeout); return zip; }, List::of, RenderAssetStoreTest::noSleep);
        new JobService(documents, Runnable::run, (v, c) -> store.update(c)).create(RenderAssetStore.JOB_VERSION);
        assertEquals(RenderAssetStore.ASSET_TIMEOUT, seen.get(), "资产包下载必须按 10 分钟超时发起");
    }

    @Test void transientDownloadFailureRetriesWithBackoffThenSucceeds() throws Exception {
        byte[] zip = zipball("aaa1111", Map.of("item-assets/APPLE.png", new byte[]{1}), "readme");
        int[] calls = {0};
        List<Long> delays = new ArrayList<>();
        RenderAssetStore store = new RenderAssetStore(files, documents, (url, timeout) -> {
            if (++calls[0] < 3) throw new java.io.IOException("Read timed out");
            return zip;
        }, List::of, delays::add);
        JobService service = new JobService(documents, Runnable::run, (v, c) -> store.update(c));
        JobService.Job job = service.create(RenderAssetStore.JOB_VERSION);
        assertEquals(3, calls[0], "首次失败后应重试 2 次（共 3 次尝试）");
        assertEquals(List.of(1000L, 2000L), delays, "重试间隔按指数退避：1s、2s");
        assertEquals("DONE", service.get(job.jobId()).status());
        assertTrue(store.render("minecraft:apple", "item").isPresent());
    }

    @Test void exhaustedDownloadRetriesReportUrlStatusAndCause() throws Exception {
        int[] calls = {0};
        RenderAssetStore store = new RenderAssetStore(files, documents, (url, timeout) -> {
            calls[0]++;
            throw new MojangClient.DownloadException(url, 404, "服务器返回非成功状态");
        }, List::of, RenderAssetStoreTest::noSleep);
        JobService service = new JobService(documents, Runnable::run, (v, c) -> store.update(c));
        JobService.Job job = service.create(RenderAssetStore.JOB_VERSION);
        assertEquals(RenderAssetStore.DOWNLOAD_RETRIES + 1, calls[0], "下载阶段只做 2 次重试");
        assertEquals("FAILED", service.get(job.jobId()).status());
        String error = service.get(job.jobId()).error();
        assertTrue(error.contains(RenderAssetStore.SOURCE_URL), "失败信息必须带来源 URL，实际：" + error);
        assertTrue(error.contains("HTTP 404"), "失败信息必须带 HTTP 状态，实际：" + error);
        assertTrue(service.eventsAfter(job.streamId(), 0).stream().anyMatch(e -> "WARN".equals(e.payload().get("level"))), "每次重试都要留下可诊断的告警日志");
    }

    @Test void writeFailureIsNotRetriedAndReportsDiagnostics() throws Exception {
        byte[] zip = zipball("abc9999", Map.of("item-assets/APPLE.png", new byte[]{1}), "readme");
        int[] calls = {0};
        failWrites = true;
        RenderAssetStore store = new RenderAssetStore(files, documents, (url, timeout) -> { calls[0]++; return zip; }, List::of, RenderAssetStoreTest::noSleep);
        JobService service = new JobService(documents, Runnable::run, (v, c) -> store.update(c));
        JobService.Job job = service.create(RenderAssetStore.JOB_VERSION);
        assertEquals(1, calls[0], "写文件失败不重试下载，下载只发生一次");
        assertEquals("FAILED", service.get(job.jobId()).status());
        String error = service.get(job.jobId()).error();
        assertTrue(error.contains("渲染图写入失败") && error.contains("renders/item/APPLE.png"), "写文件失败要带键名，实际：" + error);
        assertTrue(error.contains("磁盘已满"), "写文件失败要带原始原因，实际：" + error);
    }

    @Test void coverageCountsPublishedEntriesAndUncoveredAgainstFreshIndex() throws Exception {
        byte[] zip = zipball("ddd0004", Map.of("item-assets/APPLE.png", new byte[]{1}, "entity-assets/flat/COW.png", new byte[]{2}), "readme");
        List<online.yudream.base.plugin.mcwiki.api.McWikiApi.McItemEntry> published = List.of(
                item("1.20.6", "minecraft:apple", "item"),
                item("1.20.6", "minecraft:cow", "entity"),
                item("1.20.6", "minecraft:stone", "item"),
                item("1.21", "minecraft:apple", "item"));
        RenderAssetStore store = new RenderAssetStore(files, documents, (url, timeout) -> zip, () -> published, RenderAssetStoreTest::noSleep);
        JobService service = new JobService(documents, Runnable::run, (v, c) -> store.update(c));
        JobService.Job job = service.create(RenderAssetStore.JOB_VERSION);
        RenderAssetStore.Meta meta = store.meta().orElseThrow();
        assertEquals(2, meta.written(), "写入条目数按实际渲染图文件统计");
        assertEquals(1, meta.skipped(), "README 计入跳过的非渲染条目");
        assertEquals(3, meta.publishedItems(), "跨版本重复条目（apple）只算一次");
        assertEquals(1, meta.uncovered(), "已发布图鉴里找不到渲染图的条目数");
        assertTrue(service.eventsAfter(job.streamId(), 0).stream()
                .anyMatch(e -> String.valueOf(e.payload().get("message")).contains("已发布图鉴 3 条")), "任务日志要输出覆盖统计");
    }

    @Test void coverageIsZeroWhenNothingPublished() throws Exception {
        byte[] zip = zipball("eee0005", Map.of("item-assets/APPLE.png", new byte[]{1}), "readme");
        RenderAssetStore store = new RenderAssetStore(files, documents, (url, timeout) -> zip, List::of, RenderAssetStoreTest::noSleep);
        new JobService(documents, Runnable::run, (v, c) -> store.update(c)).create(RenderAssetStore.JOB_VERSION);
        RenderAssetStore.Meta meta = store.meta().orElseThrow();
        assertEquals(0, meta.publishedItems());
        assertEquals(0, meta.uncovered());
    }

    private static void noSleep(long millis) {}

    private static online.yudream.base.plugin.mcwiki.api.McWikiApi.McItemEntry item(String version, String id, String kind) {
        return new online.yudream.base.plugin.mcwiki.api.McWikiApi.McItemEntry(version, id, kind, id, id, List.of(), null, null);
    }

    private static byte[] safeZipball() {
        try { return zipball("fff0006", Map.of("item-assets/APPLE.png", new byte[]{1}), "readme"); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
    }

    private static byte[] zipball(String sha,Map<String,byte[]> entries,String readme) throws Exception {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(out)){
            zip.putNextEntry(new ZipEntry("Owen1212055-mc-assets-"+sha+"/README.md"));zip.write(readme.getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
            for(Map.Entry<String,byte[]> entry:entries.entrySet()){zip.putNextEntry(new ZipEntry("Owen1212055-mc-assets-"+sha+"/"+entry.getKey()));zip.write(entry.getValue());zip.closeEntry();}
        }
        return out.toByteArray();
    }
}
