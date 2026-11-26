package online.yudream.base.plugin.mcwiki.infrastructure;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import online.yudream.base.plugin.mcwiki.api.McWikiApi.McItemEntry;
import online.yudream.base.plugin.mcwiki.application.JobService;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;

/**
 * 共享渲染资产库：从 Owen1212055/mc-assets 拉取官方风格的 256x256 背包渲染图，
 * 所有导入版本共用同一份渲染图（版本导入不再各自下载贴图）。键空间：
 * renders/item/<NAME>.png、renders/entity/{flat,isometric}/<NAME>.png，NAME 为现代原版 id 大写。
 */
public final class RenderAssetStore {
    /** 伪版本号：JobService 以该值派发“一键更新渲染资产”任务，区别于真实 MC 版本导入。 */
    public static final String JOB_VERSION = "__renders__";
    public static final String SOURCE_URL = "https://codeload.github.com/Owen1212055/mc-assets/zip/refs/heads/main";
    /**
     * 资产包约 17.9MB，MojangClient 收据默认的 30 秒超时在慢链路必然失败（表现为 renders_meta 为空、
     * 公开页全部回退文字首字），因此资产包单独放宽到 10 分钟量级；小文件下载仍沿用 30 秒默认值。
     */
    public static final Duration ASSET_TIMEOUT = Duration.ofMinutes(10);
    /** 下载阶段重试次数（不含首次）；解包/写文件失败不重试，重试也无法修复本地存储问题。 */
    public static final int DOWNLOAD_RETRIES = 2;
    /** 指数退避基准：第 1 次重试等 1s，第 2 次等 2s。 */
    static final long RETRY_BASE_DELAY_MS = 1_000L;
    private static final String COLLECTION = "renders_meta";
    private static final String META_ID = "current";
    private static final Pattern GAME_VERSION = Pattern.compile("Last updated:\\s*Minecraft\\s*<!--MC TOKEN-->(.*?)<!--MC TOKEN-->");
    /** 旧版本（1.12.2 及更早）物品 id → 现代渲染名，覆盖视觉主体；未覆盖的旧 id 自然回退到缺图。 */
    private static final Map<String,String> LEGACY_ALIASES = Map.ofEntries(
            Map.entry("planks","OAK_PLANKS"), Map.entry("log","OAK_LOG"), Map.entry("log2","ACACIA_LOG"),
            Map.entry("leaves","OAK_LEAVES"), Map.entry("leaves2","ACACIA_LEAVES"), Map.entry("sapling","OAK_SAPLING"),
            Map.entry("grass","GRASS_BLOCK"), Map.entry("tallgrass","SHORT_GRASS"), Map.entry("double_plant","SUNFLOWER"),
            Map.entry("red_flower","POPPY"), Map.entry("yellow_flower","DANDELION"),
            Map.entry("wool","WHITE_WOOL"), Map.entry("carpet","WHITE_CARPET"), Map.entry("banner","WHITE_BANNER"), Map.entry("bed","RED_BED"),
            Map.entry("concrete","WHITE_CONCRETE"), Map.entry("concrete_powder","WHITE_CONCRETE_POWDER"),
            Map.entry("stained_glass","WHITE_STAINED_GLASS"), Map.entry("stained_glass_pane","WHITE_STAINED_GLASS_PANE"),
            Map.entry("stained_hardened_clay","WHITE_TERRACOTTA"), Map.entry("hardened_clay","TERRACOTTA"),
            Map.entry("silver_shulker_box","LIGHT_GRAY_SHULKER_BOX"), Map.entry("silver_glazed_terracotta","LIGHT_GRAY_GLAZED_TERRACOTTA"),
            Map.entry("stonebrick","STONE_BRICKS"), Map.entry("stone_slab","STONE_SLAB"), Map.entry("wooden_slab","OAK_SLAB"),
            Map.entry("double_stone_slab","SMOOTH_STONE_SLAB"), Map.entry("double_wooden_slab","OAK_SLAB"),
            Map.entry("fence","OAK_FENCE"), Map.entry("fence_gate","OAK_FENCE_GATE"), Map.entry("trapdoor","OAK_TRAPDOOR"),
            Map.entry("wooden_door","OAK_DOOR"), Map.entry("sign","OAK_SIGN"), Map.entry("boat","OAK_BOAT"),
            Map.entry("wooden_pressure_plate","OAK_PRESSURE_PLATE"), Map.entry("wooden_button","OAK_BUTTON"),
            Map.entry("workbench","CRAFTING_TABLE"), Map.entry("enchantment_table","ENCHANTING_TABLE"),
            Map.entry("snow_layer","SNOW"), Map.entry("snow","SNOW_BLOCK"), Map.entry("web","COBWEB"), Map.entry("waterlily","LILY_PAD"),
            Map.entry("noteblock","NOTE_BLOCK"), Map.entry("quartz_ore","NETHER_QUARTZ_ORE"), Map.entry("nether_brick","NETHER_BRICKS"),
            Map.entry("netherbrick","NETHER_BRICK"), Map.entry("end_bricks","END_STONE_BRICKS"), Map.entry("slime","SLIME_BLOCK"),
            Map.entry("magma","MAGMA_BLOCK"), Map.entry("monster_egg","INFESTED_STONE"), Map.entry("skull","SKELETON_SKULL"),
            Map.entry("golden_rail","POWERED_RAIL"), Map.entry("reeds","SUGAR_CANE"), Map.entry("dye","INK_SAC"),
            Map.entry("fish","COD"), Map.entry("cooked_fish","COOKED_COD"), Map.entry("clownfish","TROPICAL_FISH"),
            Map.entry("speckled_melon","GLISTERING_MELON_SLICE"), Map.entry("fireworks","FIREWORK_ROCKET"), Map.entry("firework_charge","FIREWORK_STAR"),
            Map.entry("record_13","MUSIC_DISC_13"), Map.entry("record_cat","MUSIC_DISC_CAT"), Map.entry("record_blocks","MUSIC_DISC_BLOCKS"),
            Map.entry("record_chirp","MUSIC_DISC_CHIRP"), Map.entry("record_far","MUSIC_DISC_FAR"), Map.entry("record_mall","MUSIC_DISC_MALL"),
            Map.entry("record_mellohi","MUSIC_DISC_MELLOHI"), Map.entry("record_stal","MUSIC_DISC_STAL"), Map.entry("record_strad","MUSIC_DISC_STRAD"),
            Map.entry("record_ward","MUSIC_DISC_WARD"), Map.entry("record_11","MUSIC_DISC_11"), Map.entry("record_wait","MUSIC_DISC_WAIT"),
            // 方块形态没有独立渲染图的 id：映射到对应物品形态
            Map.entry("redstone_wire","REDSTONE"), Map.entry("tripwire","STRING"),
            // 新版本重命名：chain 在更新版本改名为 iron_chain，渲染资产库跟随最新版命名
            Map.entry("chain","IRON_CHAIN"));

    /**
     * 形态回退规则版本。规则改动后必须 +1，否则 renders_meta 里的覆盖统计会
     * 沿用旧口径，看起来"缺图"却找不到原因。
     */
    static final int FALLBACK_RULES_VERSION = 2;

    /**
     * 后缀别名：这些 id 在注册表里有独立条目，但渲染资产库只有本体形态的图
     * （墙上的告示牌和立着的告示牌是同一张贴图）。原先只剥离 WALL_ / POTTED_
     * 前缀，对 *_wall_sign 一类后缀式命名一条都不命中，这是缺图的主要结构性来源。
     * 前缀规则与后缀规则必须共用这一张表，否则 render 与覆盖统计会分叉。
     */
    private static final Map<String,String> SUFFIX_ALIASES = Map.ofEntries(
            Map.entry("_WALL_HANGING_SIGN","_HANGING_SIGN"),
            Map.entry("_WALL_SIGN","_SIGN"),
            Map.entry("_WALL_BANNER","_BANNER"),
            Map.entry("_CANDLE_CAKE","_CANDLE"),
            Map.entry("_FLOWER_POT",""));
    /** 只在本体无图时尝试的整名映射（形态差异太大，不能走通用后缀规则）。 */
    private static final Map<String,String> FORM_ALIASES = Map.ofEntries(
            Map.entry("COCOA","COCOA_BEANS"),
            Map.entry("BEETROOTS","BEETROOT"),
            Map.entry("FARMLAND","DIRT"),
            Map.entry("FROSTED_ICE","ICE"),
            Map.entry("SPAWNER","SPAWNER"),
            Map.entry("TRIPWIRE","STRING"),
            Map.entry("REDSTONE_WIRE","REDSTONE"),
            Map.entry("WATER","WATER_BUCKET"),
            Map.entry("LAVA","LAVA_BUCKET"),
            Map.entry("FIRE","FIRE_CHARGE"),
            Map.entry("NETHER_PORTAL","OBSIDIAN"),
            Map.entry("END_PORTAL","END_PORTAL_FRAME"));

    /** 可指定超时的下载器：资产包（十几 MB）必须比小文件的 30 秒宽得多。 */
    @FunctionalInterface public interface Downloader { byte[] download(String url,Duration timeout) throws Exception; }

    /**
     * @param written 本次写入的渲染图文件数
     * @param skipped 资产包里未识别为渲染图的条目数（README、脚本等）
     * @param publishedItems 当前已发布图鉴的去重条目数（未发布时为 0）
     * @param uncovered 已发布图鉴中仍找不到渲染图的条目数
     */
    public record Meta(String commit,String gameVersion,int items,int entitiesFlat,int entitiesIsometric,long updatedAt,
                       int written,int skipped,long publishedItems,long uncovered){}

    private final PluginFileStore files; private final PluginDocumentStore documents; private final Downloader downloader;
    private final Supplier<List<McItemEntry>> publishedItems; private final LongConsumer sleeper;
    public RenderAssetStore(PluginFileStore files,PluginDocumentStore documents,Function<String,byte[]> downloader){this(files,documents,(url,timeout)->downloader.apply(url),List::of,RenderAssetStore::sleep);}
    public RenderAssetStore(PluginFileStore files,PluginDocumentStore documents,Downloader downloader){this(files,documents,downloader,List::of,RenderAssetStore::sleep);}
    public RenderAssetStore(PluginFileStore files,PluginDocumentStore documents,Downloader downloader,Supplier<List<McItemEntry>> publishedItems,LongConsumer sleeper){
        this.files=files;this.documents=documents;this.downloader=downloader;
        this.publishedItems=publishedItems==null?List::of:publishedItems;
        this.sleeper=sleeper==null?RenderAssetStore::sleep:sleeper;
    }

    /** 当前渲染资产元信息；未更新过时为空。 */
    public Optional<Meta> meta(){return documents.findById(COLLECTION,META_ID).map(m->new Meta(String.valueOf(m.getOrDefault("commit","")),String.valueOf(m.getOrDefault("gameVersion","")),number(m.get("items")),number(m.get("entitiesFlat")),number(m.get("entitiesIsometric")),longNumber(m.get("updatedAt")),number(m.get("written")),number(m.get("skipped")),longNumber(m.get("publishedItems")),longNumber(m.get("uncovered"))));}

    /** namespacedId → 渲染文件名（不含 .png）；旧 id 经别名映射到现代名。 */
    public String renderName(String namespacedId){return renderNameOf(namespacedId);}

    /** 别名映射与命名转换本身无状态，覆盖统计需要在未落盘的名称集合上复用同一套规则。 */
    private static String renderNameOf(String namespacedId){
        String path=namespacedId==null?"":namespacedId.substring(namespacedId.indexOf(':')+1);
        String alias=LEGACY_ALIASES.get(path);
        return alias!=null?alias:path.toUpperCase(Locale.ROOT);
    }

    /** 按 id 与类别取渲染图：生物优先等轴渲染、回退平面贴图；物品/方块取背包渲染图。 */
    public Optional<byte[]> render(String namespacedId,String kind){
        String name=renderName(namespacedId);
        if("entity".equals(kind)){Optional<byte[]> isometric=read("renders/entity/isometric/"+name+".png");if(isometric.isPresent())return isometric;return read("renders/entity/flat/"+name+".png");}
        for(String candidate:candidates(name)){
            Optional<byte[]> image=read("renders/item/"+candidate+".png");
            if(image.isPresent())return image;
        }
        return Optional.empty();
    }

    /**
     * 一个 id 的渲染图查找顺序：本体 → 形态别名 → 后缀别名 → 前缀剥离。
     * render 与覆盖统计都只认这一份顺序，避免"统计说缺图、实际能出图"。
     */
    private static List<String> candidates(String name){
        List<String> chain=new ArrayList<>(5);
        chain.add(name);
        String form=FORM_ALIASES.get(name);
        if(form!=null&&!form.equals(name))chain.add(form);
        for(Map.Entry<String,String> alias:SUFFIX_ALIASES.entrySet()){
            if(name.endsWith(alias.getKey())){
                String base=name.substring(0,name.length()-alias.getKey().length())+alias.getValue();
                if(!base.isEmpty())chain.add(base);
                break;
            }
        }
        if(name.startsWith("WALL_HANGING_SIGN"))chain.add("HANGING_SIGN");
        if(name.startsWith("WALL_"))chain.add(name.substring("WALL_".length()));
        if(name.startsWith("POTTED_"))chain.add(name.substring("POTTED_".length()));
        if(name.startsWith("ATTACHED_")&&name.endsWith("_STEM"))chain.add(name.substring("ATTACHED_".length()));
        return chain;
    }

    /**
     * 渲染覆盖判断，走元信息里名称清单的内存索引（适合批量构建目录，不产生文件 IO）；
     * 渲染资产尚未一键更新过时恒为 false。回退规则与 render 保持一致。
     */
    public boolean hasRender(String namespacedId,String kind){return covers(names(),namespacedId,kind);}

    /** 覆盖判断的唯一实现：与 render 共用同一份查找顺序，两者结论必须一致。 */
    private static boolean covers(NameIndex index,String namespacedId,String kind){
        String name=renderNameOf(namespacedId);
        if("entity".equals(kind))return index.iso().contains(name)||index.flat().contains(name);
        for(String candidate:candidates(name)) if(index.items().contains(candidate)) return true;
        return false;
    }

    private record NameIndex(Set<String> items, Set<String> flat, Set<String> iso) {}
    private volatile NameIndex nameIndex;
    private NameIndex names(){
        NameIndex index=nameIndex;
        if(index==null)synchronized(this){
            index=nameIndex;
            if(index==null){
                Map<String,Object> meta=documents.findById(COLLECTION,META_ID).orElse(Map.of());
                index=new NameIndex(Set.copyOf(strings(meta.get("itemNames"))),Set.copyOf(strings(meta.get("flatNames"))),Set.copyOf(strings(meta.get("isoNames"))));
                nameIndex=index;
            }
        }
        return index;
    }

    /**
     * 一键更新：下载 zipball → 写入文件库 → 清理下架渲染 → 统计覆盖 → 更新元信息。
     * 只有下载阶段做有限重试（{@link #DOWNLOAD_RETRIES} 次、指数退避）；解包与写文件失败直接抛出，
     * 所有失败信息都包含来源 URL、HTTP 状态与原始异常，避免任务日志只剩一句泛化错误无法诊断。
     */
    public void update(JobService.Control control){
        control.progress("DOWNLOAD",0,5,"正在下载 mc-assets 渲染资产包");
        byte[] zip=downloadAssets(control); control.checkpoint();
        control.progress("WRITE",1,5,"正在写入渲染图");
        String commit=""; String gameVersion="";
        int items=0, flat=0, iso=0, written=0, skipped=0;
        Set<String> itemNames=new LinkedHashSet<>(), flatNames=new LinkedHashSet<>(), isoNames=new LinkedHashSet<>();
        try(ZipInputStream in=new ZipInputStream(new ByteArrayInputStream(zip))){
            ZipEntry entry;
            while((entry=in.getNextEntry())!=null){
                if(entry.isDirectory())continue;
                String name=entry.getName(); int slash=name.indexOf('/');
                if(slash<0)continue;
                String path=name.substring(slash+1);
                if(commit.isEmpty())commit=name.substring(0,slash).replace("Owen1212055-mc-assets-","").replace("mc-assets-","");
                if("README.md".equals(path)){Matcher m=GAME_VERSION.matcher(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));if(m.find())gameVersion=m.group(1).trim();skipped++;continue;}
                String key=null;
                if(path.startsWith("item-assets/")&&path.endsWith(".png"))key="renders/item/"+path.substring("item-assets/".length());
                else if(path.startsWith("entity-assets/flat/")&&path.endsWith(".png"))key="renders/entity/flat/"+path.substring("entity-assets/flat/".length());
                else if(path.startsWith("entity-assets/isometric/")&&path.endsWith(".png"))key="renders/entity/isometric/"+path.substring("entity-assets/isometric/".length());
                if(key==null){skipped++;continue;}
                byte[] bytes=in.readAllBytes();
                try{files.put(key,new ByteArrayInputStream(bytes),bytes.length,"image/png");}
                catch(RuntimeException ex){throw new IllegalStateException("渲染图写入失败（"+key+"，已写入 "+written+" 个）："+ex.getClass().getSimpleName()+(ex.getMessage()==null?"":"："+ex.getMessage()),ex);}
                String base=path.substring(path.lastIndexOf('/')+1,path.length()-4);
                if(key.startsWith("renders/item/")){itemNames.add(base);items++;}else if(key.contains("/flat/")){flatNames.add(base);flat++;}else{isoNames.add(base);iso++;}
                if(++written%100==0){control.checkpoint();control.progress("WRITE",1,5,"已写入 "+written+" 个渲染图");}
            }
        }catch(IOException ex){throw new IllegalStateException("mc-assets 资产包解包失败（来源 "+SOURCE_URL+"，已写入 "+written+" 个渲染图）："+ex.getClass().getSimpleName()+(ex.getMessage()==null?"":"："+ex.getMessage()),ex);}
        control.checkpoint(); control.progress("CLEANUP",2,5,"正在清理已下架的渲染图");
        cleanup(itemNames,flatNames,isoNames,control);
        control.checkpoint(); control.progress("COVERAGE",3,5,"正在统计渲染覆盖");
        Coverage coverage=coverage(new NameIndex(Set.copyOf(itemNames),Set.copyOf(flatNames),Set.copyOf(isoNames)),written,skipped,control);
        control.checkpoint(); control.progress("META",4,5,"正在更新渲染资产信息");
        Map<String,Object> meta=new LinkedHashMap<>();
        meta.put("id",META_ID); meta.put("commit",commit); meta.put("gameVersion",gameVersion);
        meta.put("items",items); meta.put("entitiesFlat",flat); meta.put("entitiesIsometric",iso); meta.put("updatedAt",System.currentTimeMillis());
        meta.put("written",written); meta.put("skipped",skipped);
        meta.put("publishedItems",coverage.publishedItems()); meta.put("uncovered",coverage.uncovered());
        // 记录口径版本：别名规则改过之后，旧的 uncovered 数字不再可比，
        // 排查缺图时要先看这一项是否落后于 FALLBACK_RULES_VERSION。
        meta.put("fallbackRules",FALLBACK_RULES_VERSION);
        meta.put("itemNames",List.copyOf(itemNames)); meta.put("flatNames",List.copyOf(flatNames)); meta.put("isoNames",List.copyOf(isoNames));
        documents.save(COLLECTION,META_ID,meta);
        nameIndex=new NameIndex(Set.copyOf(itemNames),Set.copyOf(flatNames),Set.copyOf(isoNames));
        control.log("INFO","渲染资产更新完成：写入 "+written+" 个渲染图，跳过 "+skipped+" 个非渲染条目；物品 "+items+"、生物平面 "+flat+"、生物等轴 "+iso+"（源 "+commit+"，Minecraft "+gameVersion+"）");
        control.log("INFO","渲染覆盖："+coverage.describe());
    }

    /** 覆盖统计结果：相对当前已发布图鉴的去重条目数与缺图数。 */
    record Coverage(int written,int skipped,long publishedItems,long uncovered){
        String describe(){
            if(publishedItems==0)return "写入 "+written+" 个渲染图，跳过 "+skipped+" 个非渲染条目；当前没有已发布图鉴，暂无法统计覆盖";
            return "写入 "+written+" 个渲染图，跳过 "+skipped+" 个非渲染条目；已发布图鉴 "+publishedItems+" 条，其中 "+uncovered+" 条暂无对应渲染图（前端回退文字首字）";
        }
    }

    /** 统计渲染覆盖：去重后按 kind+id 判断，多个已发布版本重复的条目只算一次。 */
    private Coverage coverage(NameIndex index,int written,int skipped,JobService.Control control){
        List<McItemEntry> published;
        try{published=publishedItems.get();}
        catch(RuntimeException ex){
            control.log("WARN","统计渲染覆盖失败（读取已发布图鉴异常）："+ex.getClass().getSimpleName()+(ex.getMessage()==null?"":"："+ex.getMessage()));
            return new Coverage(written,skipped,0,0);
        }
        if(published==null||published.isEmpty())return new Coverage(written,skipped,0,0);
        Set<String> seen=new LinkedHashSet<>(); long uncovered=0;
        for(McItemEntry item:published){
            if(item==null||item.namespacedId()==null||item.namespacedId().isBlank())continue;
            String kind=item.kind()==null?"item":item.kind();
            if(!seen.add(kind+"|"+item.namespacedId()))continue;
            if(!covers(index,item.namespacedId(),kind))uncovered++;
        }
        return new Coverage(written,skipped,seen.size(),uncovered);
    }

    /** 下载资产包：失败重试 {@link #DOWNLOAD_RETRIES} 次、指数退避，每次失败都打印 URL 与 HTTP 状态。 */
    private byte[] downloadAssets(JobService.Control control){
        Exception last=null;
        int attempts=DOWNLOAD_RETRIES+1;
        for(int attempt=1;attempt<=attempts;attempt++){
            try{
                byte[] body=downloader.download(SOURCE_URL,ASSET_TIMEOUT);
                if(body==null||body.length==0)throw new IOException("响应为空");
                return body;
            }catch(Exception ex){
                last=ex;
                String reason=describe(ex);
                if(attempt<attempts){
                    long delay=RETRY_BASE_DELAY_MS<<(attempt-1);
                    control.log("WARN","渲染资产包下载失败（第 "+attempt+"/"+attempts+" 次，超时上限 "+ASSET_TIMEOUT.toSeconds()+" 秒）："+reason+"；"+delay+"ms 后重试");
                    sleepQuietly(delay,control);
                }else{
                    control.log("ERROR","渲染资产包下载失败（已尝试 "+attempts+" 次）："+reason);
                }
            }
        }
        throw new IllegalStateException("渲染资产包下载失败（已尝试 "+attempts+" 次，来源 "+SOURCE_URL+"）："+describe(last),last);
    }

    /** 失败描述统一带 URL、HTTP 状态（若有）与异常类型，保证任务日志可诊断。 */
    private static String describe(Throwable ex){
        if(ex instanceof MojangClient.DownloadException download)return download.describe();
        String message=ex.getMessage()==null?"":ex.getMessage();
        return "来源 "+SOURCE_URL+" · "+ex.getClass().getSimpleName()+(message.isBlank()?"":"："+message);
    }

    private void sleepQuietly(long delay,JobService.Control control){
        try{sleeper.accept(delay);}
        catch(RuntimeException ex){throw new IllegalStateException("渲染资产包重试等待被中断（来源 "+SOURCE_URL+"）",ex);}
        control.checkpoint();
    }

    private static void sleep(long millis){try{Thread.sleep(millis);}catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IllegalStateException("渲染资产包重试等待被中断",ex);}}

    /** 删除上一次更新存在、本次已下架的渲染文件。 */
    private void cleanup(Set<String> itemNames,Set<String> flatNames,Set<String> isoNames,JobService.Control control){
        Optional<Map<String,Object>> previous=documents.findById(COLLECTION,META_ID);
        if(previous.isEmpty())return;
        Map<String,Object> old=previous.get(); int removed=0;
        for(String name:strings(old.get("itemNames")))if(!itemNames.contains(name)){delete("renders/item/"+name+".png");removed++;}
        for(String name:strings(old.get("flatNames")))if(!flatNames.contains(name)){delete("renders/entity/flat/"+name+".png");removed++;}
        for(String name:strings(old.get("isoNames")))if(!isoNames.contains(name)){delete("renders/entity/isometric/"+name+".png");removed++;}
        if(removed>0)control.log("INFO","清理已下架渲染图 "+removed+" 个");
    }

    private Optional<byte[]> read(String key){try{return Optional.ofNullable(files.get(key)).map(file->{try{return file.inputStream().readAllBytes();}catch(IOException ex){return null;}});}catch(RuntimeException ex){return Optional.empty();}}
    private void delete(String key){try{files.delete(key);}catch(RuntimeException ignored){}}
    private List<String> strings(Object value){if(!(value instanceof List<?> list))return List.of();List<String> out=new ArrayList<>();for(Object v:list)out.add(String.valueOf(v));return out;}
    private int number(Object value){return value instanceof Number n?n.intValue():0;}
    private long longNumber(Object value){return value instanceof Number n?n.longValue():0L;}
}
