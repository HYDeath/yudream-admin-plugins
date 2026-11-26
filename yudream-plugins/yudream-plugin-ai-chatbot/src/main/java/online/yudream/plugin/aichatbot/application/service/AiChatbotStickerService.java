package online.yudream.plugin.aichatbot.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotSticker;
import online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotImageDecoder;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class AiChatbotStickerService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String COLLECTION = "stickers";
    private static final int MAX_STICKERS = 2000;
    private final PluginDocumentStore documents;
    private final PluginFileStore files;
    public record Page(List<AiChatbotSticker> items, long total, int page, int size) { }

    public AiChatbotStickerService(PluginDocumentStore documents, PluginFileStore files) { this.documents = documents; this.files = files; }

    public synchronized AiChatbotSticker add(AiChatbotImageDecoder.Image image, String name, String description, List<String> tags,
            String coverage, String connectionId, String channelId, String source, boolean enabled) {
        return add(image, name, description, tags, coverage, connectionId, channelId, source, enabled, "", "");
    }

    public synchronized AiChatbotSticker add(AiChatbotImageDecoder.Image image, String name, String description, List<String> tags,
            String coverage, String connectionId, String channelId, String source, boolean enabled, String riskLevel, String riskReason) {
        String connection = text(connectionId), channel = text(channelId);
        if (connection.isBlank() != channel.isBlank()) throw new IllegalArgumentException("群范围必须同时选择连接和群聊");
        String hash = hash(image.bytes());
        String id = hash((connection + "\u0000" + channel + "\u0000" + hash).getBytes(StandardCharsets.UTF_8));
        var existing = documents.findById(COLLECTION, id);
        if (existing.isPresent()) return sticker(existing.get());
        if (documents.count(COLLECTION) >= MAX_STICKERS) throw new IllegalArgumentException("表情包库已达到 2000 张上限，请清理后继续");
        String fileKey = files.put(id, new ByteArrayInputStream(image.bytes()), image.bytes().length, image.contentType());
        var sticker = new AiChatbotSticker(id, limited(name, 120), limited(description, 6000), tags(tags), image.contentType(),
                image.bytes().length, image.frameCount(), limited(coverage, 2000), connection, channel, source, enabled, System.currentTimeMillis(),
                limited(riskLevel, 20), limited(riskReason, 1000));
        try {
            Map<String, Object> document = new LinkedHashMap<>();
            document.put("sticker", JSON.convertValue(sticker, Map.class)); document.put("fileKey", fileKey);
            documents.save(COLLECTION, id, document);
            return sticker;
        } catch (RuntimeException error) { files.delete(fileKey); throw error; }
    }

    public Page page(String query, String source, String status, int page, int size) {
        int current = Math.max(1, page), length = Math.clamp(size, 1, 50);
        var filtered = all().stream().filter(sticker -> matches(sticker, query))
                .filter(sticker -> text(source).isBlank() || source.equals(sticker.source()))
                .filter(sticker -> text(status).isBlank() || ("enabled".equals(status) == sticker.enabled()))
                .sorted(Comparator.comparingLong(AiChatbotSticker::createdAt).reversed()).toList();
        return new Page(filtered.stream().skip((long) (current - 1) * length).limit(length).toList(), filtered.size(), current, length);
    }

    public List<AiChatbotSticker> search(String connectionId, String channelId, String query, int limit) {
        if (text(query).isBlank()) return List.of();
        return all().stream().filter(AiChatbotSticker::enabled).filter(sticker -> visible(sticker, connectionId, channelId))
                .filter(sticker -> matches(sticker, query)).sorted(Comparator.comparingInt((AiChatbotSticker sticker) -> score(sticker, query)).reversed())
                .limit(Math.clamp(limit, 1, 5)).toList();
    }

    /** 回复前提供少量可见候选，模型可以直接按语境选择，避免必须先想到调用检索工具。 */
    public List<AiChatbotSticker> suggest(String connectionId, String channelId, String message, List<String> recentIds) {
        var candidates = new ArrayList<>(all().stream().filter(AiChatbotSticker::enabled)
                .filter(sticker -> visible(sticker, connectionId, channelId))
                .filter(sticker -> !recentIds.contains(sticker.id())).toList());
        // 同分候选轮换，避免库中排列靠前的几张长期占用全部展示机会。
        Collections.shuffle(candidates);
        candidates.sort(Comparator.comparingInt((AiChatbotSticker sticker) -> score(sticker, message)).reversed());
        return candidates.stream().limit(6).toList();
    }

    public AiChatbotSticker get(String id) { return sticker(document(id)); }

    public byte[] content(String id) {
        Map<String, Object> value = document(id);
        try (var input = files.get(String.valueOf(value.get("fileKey"))).inputStream()) {
            return online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotRemoteClient.bounded(input,
                    online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotRemoteClient.MAX_IMAGE_BYTES);
        } catch (java.io.IOException error) { throw new IllegalStateException("读取表情包失败", error); }
    }

    public byte[] thumbnail(String id) { return new AiChatbotImageDecoder().thumbnail(content(id), 160); }

    public AiChatbotSticker getVisible(String id, String connectionId, String channelId) {
        var sticker = get(id);
        if (!sticker.enabled() || !visible(sticker, connectionId, channelId)) throw new IllegalArgumentException("表情包已停用或不属于当前群");
        return sticker;
    }

    public synchronized AiChatbotSticker update(String id, String name, String description, List<String> tags, boolean enabled) {
        var current = get(id);
        var updated = new AiChatbotSticker(current.id(), limited(name, 120), limited(description, 6000), tags(tags), current.contentType(),
                current.byteSize(), current.frameCount(), current.frameCoverage(), current.connectionId(), current.channelId(), current.source(), enabled, current.createdAt(),
                current.riskLevel(), current.riskReason());
        var value = new LinkedHashMap<>(document(id)); value.put("sticker", JSON.convertValue(updated, Map.class)); documents.save(COLLECTION, id, value); return updated;
    }

    public synchronized void delete(String id) { var document = document(id); files.delete(String.valueOf(document.get("fileKey"))); documents.delete(COLLECTION, id); }

    private Map<String, Object> document(String id) { return documents.findById(COLLECTION, id).orElseThrow(() -> new IllegalArgumentException("表情包不存在")); }
    private AiChatbotSticker sticker(Map<String, Object> document) { return JSON.convertValue(document.get("sticker"), AiChatbotSticker.class); }
    private List<AiChatbotSticker> all() {
        List<AiChatbotSticker> result = new ArrayList<>();
        for (int page = 1; page <= MAX_STICKERS / 100; page++) {
            var values = documents.findAll(COLLECTION, page, 100);
            values.forEach(value -> result.add(sticker(value)));
            if (values.size() < 100) break;
        }
        return result;
    }
    private boolean visible(AiChatbotSticker sticker, String connection, String channel) {
        return sticker.connectionId().isBlank() && sticker.channelId().isBlank()
                || sticker.connectionId().equals(connection) && sticker.channelId().equals(channel);
    }
    private boolean matches(AiChatbotSticker sticker, String query) { return text(query).isBlank() || score(sticker, query) > 0; }
    private int score(AiChatbotSticker sticker, String query) {
        String name = sticker.name().toLowerCase(Locale.ROOT), description = sticker.description().toLowerCase(Locale.ROOT);
        String normalized = text(query).toLowerCase(Locale.ROOT);
        String haystack = name + " " + description + " " + String.join(" ", sticker.tags()).toLowerCase(Locale.ROOT);
        int score = 0;
        for (String term : normalized.split("[\\s,，、。！？!?;；]+")) if (!term.isBlank() && haystack.contains(term))
            score += name.contains(term) ? 4 : 1;
        // 中文自然句通常没有空格；反向匹配标签可以识别“真的太开心了”中的“开心”。
        for (String tag : sticker.tags()) if (tag.length() >= 2 && normalized.contains(tag.toLowerCase(Locale.ROOT))) score += 3;
        return score;
    }
    private static List<String> tags(List<String> values) { return values == null ? List.of() : values.stream().map(value -> limited(value, 40)).filter(value -> !value.isBlank()).distinct().limit(20).toList(); }
    private static String text(String value) { return value == null ? "" : value.strip(); }
    private static String limited(String value, int length) { String text = text(value); return text.substring(0, Math.min(text.length(), length)); }
    private static String hash(byte[] bytes) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); } catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); } }
}
