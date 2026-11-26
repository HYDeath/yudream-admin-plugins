package online.yudream.base.plugin.mcwiki.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.mcwiki.api.McWikiApi;
import online.yudream.base.plugin.mcwiki.infrastructure.AssetIndexImporter;
import online.yudream.base.plugin.mcwiki.infrastructure.ClientJarExtractor;
import online.yudream.base.plugin.mcwiki.infrastructure.LangMerger;
import online.yudream.base.plugin.mcwiki.infrastructure.MojangClient;
import online.yudream.base.plugin.mcwiki.infrastructure.WikiCatalogIndex;
import online.yudream.base.plugin.mcwiki.infrastructure.WikiResourceRepository;

/**
 * 版本导入流水线：只导入名称（含中文）、配方、生物 id 与方块状态。
 * 物品渲染图由共享渲染资产库（RenderAssetStore）统一提供，各版本不再下载贴图。
 */
public final class WikiImportPipeline {
    private static final int PHASES = 6;
    private final MojangClient mojang; private final WikiVersionService versions; private final ClientJarExtractor extractor; private final WikiResourceRepository resources; private final AssetIndexImporter assets; private final WikiCatalogIndex catalogs;
    public WikiImportPipeline(MojangClient mojang, WikiVersionService versions, ClientJarExtractor extractor, WikiResourceRepository resources, AssetIndexImporter assets, WikiCatalogIndex catalogs){this.mojang=mojang;this.versions=versions;this.extractor=extractor;this.resources=resources;this.assets=assets;this.catalogs=catalogs;}
    public void run(String version, JobService.Control control){
        control.progress("VERSION_DETAILS",0,PHASES,"正在读取版本详情");
        McWikiApi.McVersionInfo info=versions.require(version); JsonNode details=mojang.versionDetails(info.url());
        String clientUrl=details.path("downloads").path("client").path("url").asText(null); if(clientUrl==null||clientUrl.isBlank())throw new IllegalStateException("版本详情没有客户端 JAR 下载地址");
        String serverUrl=details.path("downloads").path("server").path("url").asText(null);
        control.checkpoint(); control.progress("CLIENT_JAR",1,PHASES,"正在下载客户端 JAR");
        Path jar=null; Path serverJar=null; try {
            jar=Files.createTempFile("mc-wiki-", ".jar"); Files.write(jar,mojang.download(clientUrl)); control.checkpoint();
            // 1.13 起配方/标签/战利品表（data/ 目录）只存在于服务端 JAR，客户端 JAR 仅含 assets/
            control.progress("SERVER_JAR",2,PHASES,"正在下载服务端 JAR（配方与标签数据）");
            if(serverUrl==null||serverUrl.isBlank())control.log("WARN","版本详情没有服务端 JAR 下载地址，将只解析客户端 JAR（仅适用于 1.12.2 及更早版本）");
            else {serverJar=Files.createTempFile("mc-wiki-server-", ".jar"); Files.write(serverJar,mojang.download(serverUrl));}
            control.checkpoint(); control.progress("ASSET_INDEX",3,PHASES,"正在下载中文语言文件");
            String assetIndexUrl=details.path("assetIndex").path("url").asText(null);
            byte[] zhLang=assetIndexUrl==null||assetIndexUrl.isBlank()?null:assets.importZhLang(assetIndexUrl,control);
            control.checkpoint(); control.progress("PARSE_JAR",4,PHASES,"正在解析语言、配方、标签和实体战利品"); ClientJarExtractor.Extraction data=extractor.extract(jar,serverJar,zhLang);
            control.checkpoint(); control.progress("SAVE_RECORDS",5,PHASES,"正在写入物品、生物与配方清单");
            Map<String,String> kinds=new java.util.LinkedHashMap<>();
            Map<String,LangMerger.Name> namesById=new java.util.LinkedHashMap<>();
            // 语言文件里混着大量"变体键"（banner.base.black、*_wall_sign 之类），
            // LangMerger.namespaced() 只剥前缀不校验注册表，直接收会把语言键当成物品。
            // 权威判据就在同一个 JAR 里：物品模型的目录名 = 真实物品 id，
            // 再加方块状态名 = 真实方块 id。两者都不命中的条目一律丢弃。
            boolean registryKnown=!data.itemModelIds().isEmpty()||!data.blockstates().isEmpty();
            int droppedUnknown=0;
            for(Map.Entry<String,LangMerger.Name> entry:data.names().entrySet()){
                String key=entry.getKey(); String id=LangMerger.namespaced(key); if(id==null)continue;
                String kind=key.startsWith("block.minecraft.")?"block":key.startsWith("entity.minecraft.")?"entity":"item";
                if(registryKnown&&!"entity".equals(kind)){
                    String path=id.substring(id.indexOf(':')+1);
                    if(!inRegistry(data.itemModelIds(),data.blockstates(),path)){droppedUnknown++;continue;}
                }
                // 名称与原语言键成对保存：反推语言键对变体键必然 miss，会造出一批"有条目无名称"。
                kinds.put(id,kind); namesById.put(id,entry.getValue());
            }
            if(droppedUnknown>0)control.log("INFO","已丢弃 "+droppedUnknown+" 个不在物品模型/方块状态注册表中的语言键");
            for(String entity:data.entityIds())kinds.putIfAbsent("minecraft:"+entity,"entity");
            for(String path:data.blockstates().keySet()){kinds.putIfAbsent("minecraft:"+path,"block");resources.saveBlockstate(version,path,data.blockstates().get(path));}
            int savedItems=0;
            for(Map.Entry<String,String> entry:kinds.entrySet()){String id=entry.getKey(),kind=entry.getValue();LangMerger.Name name=namesById.get(id);resources.saveItem(new McWikiApi.McItemEntry(version,id,kind,name==null?null:name.en(),name==null?null:name.zh(),List.of(),null,""));savedItems++;}
            int savedRecipes=0;
            for(ClientJarExtractor.RecipeRecord recipe:data.recipes()) if(recipe.resultId()!=null){resources.saveRecipe(new McWikiApi.McRecipe(recipe.id(),version,recipe.type(),recipe.resultId(),recipe.resultCount(),recipe.ingredients(),recipe.grid(),recipe.rawJson()));savedRecipes++;}
            resources.saveImport(version,savedItems,savedRecipes);
            catalogs.invalidate(version);
            if(savedRecipes==0)control.log("WARN","本次导入没有解析到任何配方：1.13 起配方只存在于服务端 JAR，请检查该版本是否提供了服务端下载或 JAR 结构是否兼容");
            for(String diagnostic:data.diagnostics())control.log("WARN",diagnostic); control.progress("DONE",PHASES,PHASES,"已导入 "+savedItems+" 个条目、 "+savedRecipes+" 个配方；诊断 "+data.diagnostics().size()+" 条");
        } catch(java.io.IOException ex){throw new IllegalStateException("导入临时文件处理失败",ex);} finally {if(jar!=null)try{Files.deleteIfExists(jar);}catch(Exception ignored){} if(serverJar!=null)try{Files.deleteIfExists(serverJar);}catch(Exception ignored){}}
    }

    /**
     * 语言键对应的路径是否真的存在于注册表：物品模型目录名或方块状态名任一命中即为真。
     * 抽成静态方法是为了能单独单测——这条判据决定了整份图鉴会不会混进语言键假条目。
     */
    static boolean inRegistry(java.util.Set<String> itemModels,java.util.Map<String,String> blockstates,String path){
        return itemModels.contains(path)||blockstates.containsKey(path);
    }
}
