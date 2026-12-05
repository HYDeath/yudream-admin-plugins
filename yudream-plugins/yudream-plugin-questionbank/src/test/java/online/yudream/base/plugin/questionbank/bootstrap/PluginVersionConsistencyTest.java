package online.yudream.base.plugin.questionbank.bootstrap;

import online.yudream.base.plugin.spi.annotation.PluginSpec;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** 宿主读 plugin.yml；代码里的 @PluginSpec 版本必须与之一致，避免日志/诊断里出现过期版本号。 */
class PluginVersionConsistencyTest {
    @Test
    void pluginSpecVersionMatchesPluginYml() throws Exception {
        String yml;
        try (InputStream in = QuestionBankPlugin.class.getClassLoader().getResourceAsStream("plugin.yml")) {
            assertNotNull(in, "plugin.yml on classpath");
            yml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String version = yml.lines().filter(line -> line.startsWith("version:"))
                .map(line -> line.substring("version:".length()).trim()).findFirst().orElseThrow();
        assertEquals(version, QuestionBankPlugin.class.getAnnotation(PluginSpec.class).version());
    }
}
