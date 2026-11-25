package online.yudream.base.plugin.polls.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** 请求体 JSON 解析（插件 HTTP 层 body 为 String）。 */
public final class JsonSupport {
    private final ObjectMapper mapper;

    public JsonSupport(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public <T> T read(String body, Class<T> type) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        try {
            return mapper.readValue(body, type);
        }
        catch (Exception e) {
            throw new IllegalArgumentException("请求体不是合法的 JSON：" + e.getMessage());
        }
    }

    public JsonNode readTree(String raw) {
        try {
            return mapper.readTree(raw == null ? "{}" : raw);
        }
        catch (Exception e) {
            throw new IllegalArgumentException("内容不是合法的 JSON：" + e.getMessage());
        }
    }

    public ObjectNode emptyObject() {
        return mapper.createObjectNode();
    }

    public String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        }
        catch (Exception e) {
            throw new IllegalStateException("序列化失败：" + e.getMessage(), e);
        }
    }

    public java.util.List<String> readStringList(JsonNode node) {
        java.util.List<String> values = new java.util.ArrayList<>();
        if (node != null && node.isArray()) {
            node.forEach(item -> {
                if (item != null && !item.isNull()) {
                    values.add(item.asText(""));
                }
            });
        }
        return values;
    }
}
