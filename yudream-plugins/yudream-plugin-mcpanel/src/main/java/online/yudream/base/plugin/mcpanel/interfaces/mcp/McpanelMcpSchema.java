package online.yudream.base.plugin.mcpanel.interfaces.mcp;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** 校验本插件参数清单使用的 JSON Schema 子集，不依赖宿主是否执行 schema 校验。 */
final class McpanelMcpSchema {
    private McpanelMcpSchema() { }

    @SuppressWarnings("unchecked")
    static void validate(Map<String, Object> schema, Object value, String path) {
        String type = (String) schema.get("type");
        boolean valid = switch (type == null ? "" : type) {
            case "object" -> value instanceof Map<?, ?>;
            case "array" -> value instanceof List<?>;
            case "string" -> value instanceof String;
            case "boolean" -> value instanceof Boolean;
            case "integer" -> isInteger(value);
            default -> throw new IllegalStateException("未支持的 MCP 参数类型：" + type);
        };
        if (!valid) throw new IllegalArgumentException(path + " 必须为 " + type);
        if (schema.get("enum") instanceof List<?> values && !values.contains(value)) {
            throw new IllegalArgumentException(path + " 必须为 " + values + " 之一");
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> properties = (Map<String, Object>) schema.getOrDefault("properties", Map.of());
            if (schema.get("required") instanceof List<?> required) {
                for (Object key : required) {
                    if (!map.containsKey(key) || map.get(key) == null) throw new IllegalArgumentException(path + "." + key + " 必填");
                }
            }
            for (var entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) throw new IllegalArgumentException(path + " 的键必须是字符串");
                if (properties.get(key) instanceof Map<?, ?> field) {
                    validate((Map<String, Object>) field, entry.getValue(), path + "." + key);
                } else if (Boolean.FALSE.equals(schema.get("additionalProperties"))) {
                    throw new IllegalArgumentException(path + " 不接受参数：" + key);
                } else if (schema.get("additionalProperties") instanceof Map<?, ?> additional) {
                    validate((Map<String, Object>) additional, entry.getValue(), path + "." + key);
                }
            }
        } else if (value instanceof List<?> list) {
            bound(schema, "minItems", "maxItems", list.size(), path);
            Map<String, Object> items = (Map<String, Object>) schema.get("items");
            if (items == null) throw new IllegalStateException("数组参数缺少 items：" + path);
            for (int i = 0; i < list.size(); i++) validate(items, list.get(i), path + "[" + i + "]");
        } else if (value instanceof String text) {
            bound(schema, "minLength", "maxLength", text.length(), path);
        } else if (value instanceof Number number) {
            BigDecimal decimal = new BigDecimal(number.toString());
            if (schema.get("minimum") instanceof Number lower && decimal.compareTo(new BigDecimal(lower.toString())) < 0
                    || schema.get("maximum") instanceof Number upper && decimal.compareTo(new BigDecimal(upper.toString())) > 0) {
                throw new IllegalArgumentException(path + " 超出允许范围");
            }
        }
    }

    private static boolean isInteger(Object value) {
        if (!(value instanceof Number number)) return false;
        try {
            new BigDecimal(number.toString()).longValueExact();
            return true;
        } catch (ArithmeticException | NumberFormatException error) {
            return false;
        }
    }

    private static void bound(Map<String, Object> schema, String lowerKey, String upperKey, long count, String path) {
        if (schema.get(lowerKey) instanceof Number lower && count < lower.longValue()
                || schema.get(upperKey) instanceof Number upper && count > upper.longValue()) {
            throw new IllegalArgumentException(path + " 的长度或数量超出允许范围");
        }
    }
}
