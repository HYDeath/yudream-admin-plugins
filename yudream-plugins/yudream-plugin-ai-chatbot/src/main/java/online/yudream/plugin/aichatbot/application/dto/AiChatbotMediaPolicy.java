package online.yudream.plugin.aichatbot.application.dto;

/** 群内收集的图片只在本群检索；管理员上传的共享图片由管理端明确指定。 */
public record AiChatbotMediaPolicy(boolean recognizeImages, boolean collectStickers,
                                    boolean stickerReplies, boolean imageSearch) {
    public static AiChatbotMediaPolicy defaults() { return new AiChatbotMediaPolicy(true, true, true, false); }
}
