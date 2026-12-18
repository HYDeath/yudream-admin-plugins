package online.yudream.plugin.aichatbot.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotGroupPolicy;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

public final class ChatbotTestSupport {
    public static final ObjectMapper JSON = new ObjectMapper();
    private ChatbotTestSupport() { }
    public static AiChatbotGroupPolicy policy(Map<String, Object> changes) {
        Map<String, Object> values = JSON.convertValue(AiChatbotGroupPolicy.defaults("connection", "group"), Map.class);
        // 未显式提供新模型列表的测试按旧策略迁移，避免默认值伪装成用户的新配置。
        values.remove("chatModels"); values.remove("memoryModels");
        values.put("randomProbability", 0d);
        Map<String, Object> conversation = JSON.convertValue(online.yudream.plugin.aichatbot.application.dto.AiChatbotConversationPolicy.defaults(), Map.class);
        conversation.put("mode", "RANDOM"); conversation.put("mentionOnly", false); conversation.put("mergeWindowMillis", 0); conversation.put("replyIntervalMillis", 0);
        values.putAll(changes);
        if (changes.get("conversation") instanceof Map<?, ?> patch) patch.forEach((key, value) -> conversation.put(String.valueOf(key), value));
        values.put("conversation", conversation);
        return JSON.convertValue(values, AiChatbotGroupPolicy.class);
    }
    public static online.yudream.base.plugin.spi.system.ai.PluginAiService ai() {
        return proxy(online.yudream.base.plugin.spi.system.ai.PluginAiService.class, (method, args) -> switch (method) {
            case "providers" -> List.of(new online.yudream.base.plugin.spi.system.ai.PluginAiProviderOption("system-vision", "视觉端点", List.of(
                    new online.yudream.base.plugin.spi.system.ai.PluginAiModelOption("vision", "视觉模型", true),
                    new online.yudream.base.plugin.spi.system.ai.PluginAiModelOption("text", "文本模型", false))));
            default -> throw new AssertionError("不应调用 " + method);
        });
    }
    public static byte[] png(Color color) {
        try {
            BufferedImage image = new BufferedImage(3, 3, BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics(); graphics.setColor(color); graphics.fillRect(0, 0, 3, 3); graphics.dispose();
            ByteArrayOutputStream output = new ByteArrayOutputStream(); ImageIO.write(image, "png", output); return output.toByteArray();
        } catch (java.io.IOException error) { throw new AssertionError(error); }
    }
    @SuppressWarnings("unchecked") public static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> action) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class[]{type}, (object, method, arguments) -> {
            if (method.getName().equals("toString")) return type.getSimpleName();
            return action.apply(method.getName(), arguments == null ? new Object[0] : arguments);
        });
    }
    public static final class Documents implements PluginDocumentStore {
        private final Map<String, Map<String, Map<String, Object>>> collections = new LinkedHashMap<>();
        @Override public synchronized Map<String, Object> save(String collection, String id, Map<String, Object> value) {
            var copy = new LinkedHashMap<>(value);
            // 宿主 Mongo 和沙箱文档存储都会在保存时补入文档标识。
            copy.put("id", id);
            collections.computeIfAbsent(collection, ignored -> new LinkedHashMap<>()).put(id, copy); return copy;
        }
        @Override public synchronized Optional<Map<String, Object>> findById(String collection, String id) { return Optional.ofNullable(collections.getOrDefault(collection, Map.of()).get(id)); }
        @Override public synchronized List<Map<String, Object>> findAll(String collection, int page, int size) {
            return new ArrayList<>(collections.getOrDefault(collection, Map.of()).values()).stream().skip((long) (page - 1) * size).limit(size).toList();
        }
        @Override public synchronized List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) {
            return new ArrayList<>(collections.getOrDefault(collection, Map.of()).values()).stream().filter(item -> java.util.Objects.equals(item.get(field), value)).skip((long) (page - 1) * size).limit(size).toList();
        }
        @Override public synchronized long count(String collection) { return collections.getOrDefault(collection, Map.of()).size(); }
        @Override public synchronized void delete(String collection, String id) { if (collections.containsKey(collection)) collections.get(collection).remove(id); }
    }
    public static final class Files implements PluginFileStore {
        public final Map<String, byte[]> bytes = new LinkedHashMap<>();
        private final Map<String, String> types = new LinkedHashMap<>();
        @Override public String put(String name, InputStream input, long size, String contentType) {
            try { String key = "file:" + name; bytes.put(key, input.readAllBytes()); types.put(key, contentType); return key; }
            catch (java.io.IOException error) { throw new AssertionError(error); }
        }
        @Override public PluginStoredFile get(String key) { return new PluginStoredFile(key, types.get(key), (long) bytes.get(key).length, new ByteArrayInputStream(bytes.get(key))); }
        @Override public synchronized void delete(String key) { bytes.remove(key); types.remove(key); }
    }
    public static final class Secrets implements PluginSecretStore {
        public final Map<String, byte[]> values = new LinkedHashMap<>();
        @Override public void put(String key, byte[] value) { values.put(key, value); }
        @Override public Optional<byte[]> get(String key) { return Optional.ofNullable(values.get(key)); }
        @Override public boolean delete(String key) { return values.remove(key) != null; }
    }
}
