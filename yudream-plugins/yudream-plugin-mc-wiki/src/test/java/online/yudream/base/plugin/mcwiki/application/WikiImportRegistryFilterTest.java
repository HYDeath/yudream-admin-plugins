package online.yudream.base.plugin.mcwiki.application;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 语言键 → 条目 的存在性判据。
 *
 * 背景：语言文件里混着大量变体键（banner.base.black、white_wall_sign 之类），
 * LangMerger.namespaced() 只剥前缀不校验注册表，直接收会把语言键当成物品写进图鉴，
 * 一度产出近千条假条目。这里的判据决定整份图鉴干不干净，所以单独覆盖。
 */
class WikiImportRegistryFilterTest {

    private static final Set<String> ITEM_MODELS = Set.of(
            "stone", "oak_sign", "white_banner", "candle", "short_grass");

    private static final Map<String, String> BLOCKSTATES = Map.of(
            "water", "{}", "lava", "{}", "oak_leaves", "{}");

    @Test
    void itemModelPathIsAccepted() {
        assertTrue(WikiImportPipeline.inRegistry(ITEM_MODELS, BLOCKSTATES, "stone"));
        assertTrue(WikiImportPipeline.inRegistry(ITEM_MODELS, BLOCKSTATES, "oak_sign"));
    }

    @Test
    void blockstateOnlyPathIsAccepted() {
        // 水、岩浆没有对应的物品模型，但方块状态里有，应视为真实方块
        assertTrue(WikiImportPipeline.inRegistry(ITEM_MODELS, BLOCKSTATES, "water"));
        assertTrue(WikiImportPipeline.inRegistry(ITEM_MODELS, BLOCKSTATES, "lava"));
    }

    @Test
    void variantKeyIsRejected() {
        // 这几个是语言文件里的变体键：注册表中不存在同名条目
        assertFalse(WikiImportPipeline.inRegistry(ITEM_MODELS, BLOCKSTATES, "banner.base.black"));
        assertFalse(WikiImportPipeline.inRegistry(ITEM_MODELS, BLOCKSTATES, "white.wall_banner"));
        assertFalse(WikiImportPipeline.inRegistry(ITEM_MODELS, BLOCKSTATES, "cocoa.0.0"));
    }

    @Test
    void unknownKeyIsRejected() {
        assertFalse(WikiImportPipeline.inRegistry(ITEM_MODELS, BLOCKSTATES, "definitely_not_a_real_item"));
    }

    @Test
    void registryLookupIsCaseSensitiveToRegistryNames() {
        // 注册表路径一律小写下划线；大写形式说明上游没做规范化，应被丢弃而不是猜测匹配
        assertFalse(WikiImportPipeline.inRegistry(ITEM_MODELS, BLOCKSTATES, "STONE"));
    }

    @Test
    void emptyRegistryRejectsEverything() {
        // registryKnown 为假时上层会跳过校验，这里只保证判据本身不把空集合当作"全部命中"
        assertFalse(WikiImportPipeline.inRegistry(Set.of(), Map.of(), "stone"));
    }
}
