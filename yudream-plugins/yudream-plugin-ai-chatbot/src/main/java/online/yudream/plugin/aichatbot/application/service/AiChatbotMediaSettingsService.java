package online.yudream.plugin.aichatbot.application.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.system.ai.PluginAiService;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotMediaSettings;
import online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotRemoteClient;
import java.util.Map;

public final class AiChatbotMediaSettingsService {
    private static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private final PluginDocumentStore documents;
    private final PluginSecretStore secrets;
    private final PluginAiService ai;
    public AiChatbotMediaSettingsService(PluginDocumentStore documents, PluginSecretStore secrets, PluginAiService ai) {
        this.documents = documents; this.secrets = secrets; this.ai = ai;
    }
    public AiChatbotMediaSettings get() {
        var settings = documents.findById("media-settings", "global")
                .map(value -> JSON.convertValue(value.get("settings"), AiChatbotMediaSettings.class))
                .orElseGet(AiChatbotMediaSettings::defaults);
        // 历史 URL/model/key 不映射为系统供应商；管理员选择系统模型后才能重新启用。
        return new AiChatbotMediaSettings(settings.visionEnabled() && !settings.visionProviderCode().isBlank() && !settings.visionModelCode().isBlank(),
                settings.visionProviderCode(), settings.visionModelCode(), settings.gifStrategy(), settings.maxGifFrames(), settings.maxImagesPerMessage(),
                settings.imageSearchEnabled(), settings.searchProvider(), settings.searchEndpoint());
    }
    public synchronized AiChatbotMediaSettings save(AiChatbotMediaSettings settings) {
        if (settings == null) throw new IllegalArgumentException("媒体配置不能为空");
        if (settings.visionEnabled()) requireVisionModel(settings);
        if (!"ALL".equals(settings.gifStrategy()) && !"SAMPLE".equals(settings.gifStrategy())) throw new IllegalArgumentException("GIF 模式仅支持 ALL 或 SAMPLE");
        if (settings.maxGifFrames() < 1 || settings.maxGifFrames() > 120 || settings.maxImagesPerMessage() < 1 || settings.maxImagesPerMessage() > 5)
            throw new IllegalArgumentException("GIF 帧数范围为 1–120，每条图片数范围为 1–5");
        if (!"commons".equals(settings.searchProvider()) && !"searxng".equals(settings.searchProvider())) throw new IllegalArgumentException("搜图来源仅支持 commons 或 searxng");
        if ("searxng".equals(settings.searchProvider())) AiChatbotRemoteClient.publicUri(settings.searchEndpoint());
        documents.save("media-settings", "global", Map.of("settings", JSON.convertValue(settings, Map.class)));
        secrets.delete("vision-api-key");
        return get();
    }
    public void requireVisionModel(AiChatbotMediaSettings settings) {
        boolean valid = ai.providers().stream().filter(p -> p.code().equals(settings.visionProviderCode()))
                .flatMap(p -> p.models().stream()).anyMatch(m -> m.code().equals(settings.visionModelCode()) && m.vision());
        if (!valid) throw new IllegalArgumentException("请选择系统 AI 中已配置且支持视觉输入的模型");
    }
}
