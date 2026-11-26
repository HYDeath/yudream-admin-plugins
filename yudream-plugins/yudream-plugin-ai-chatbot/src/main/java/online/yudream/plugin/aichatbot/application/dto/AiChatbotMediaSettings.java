package online.yudream.plugin.aichatbot.application.dto;

public record AiChatbotMediaSettings(boolean visionEnabled, String visionProviderCode, String visionModelCode,
        String gifStrategy, int maxGifFrames, int maxImagesPerMessage,
        boolean imageSearchEnabled, String searchProvider, String searchEndpoint) {
    public AiChatbotMediaSettings {
        visionProviderCode = visionProviderCode == null ? "" : visionProviderCode.strip();
        visionModelCode = visionModelCode == null ? "" : visionModelCode.strip();
        gifStrategy = gifStrategy == null ? "ALL" : gifStrategy;
        searchProvider = searchProvider == null ? "commons" : searchProvider;
        searchEndpoint = searchEndpoint == null ? "" : searchEndpoint.strip();
    }
    public static AiChatbotMediaSettings defaults() {
        return new AiChatbotMediaSettings(false, "", "", "ALL", 48, 3, false, "commons", "");
    }
}
