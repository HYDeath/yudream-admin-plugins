package online.yudream.base.plugin.polls.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.polls.domain.DocValues;
import online.yudream.base.plugin.polls.infrastructure.JsonSupport;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * 插件设置（settings 集合/global）。
 *
 * <p>字段定义在 {@code settings-schema.json}，管理端据此自动渲染设置页；
 * 写入时按 schema 逐项校验并把类型收敛（开关 → boolean，数字 → 区间内的整数）。
 * 所有业务判断都走本类提供的强类型 getter，不在业务代码里读裸 Map。</p>
 */
public final class SettingsService {
    public static final String COLLECTION = "polls_settings";
    public static final String DOC_ID = "global";

    // === 功能开关 ===
    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_PROPOSALS_ENABLED = "proposals.enabled";
    public static final String KEY_RESULTS_BEFORE_END = "results.beforeEndDefault";
    public static final String KEY_VOTER_NAMES = "results.showVoterNamesDefault";

    // === 参与参数 ===
    public static final String KEY_MAX_OPTIONS = "vote.maxOptions";
    public static final String KEY_MIN_OPTIONS = "vote.minOptions";
    public static final String KEY_MAX_OPTION_TEXT = "vote.maxOptionTextLength";
    public static final String KEY_DEFAULT_DURATION_DAYS = "vote.defaultDurationDays";
    public static final String KEY_ALLOW_REVOTE_DEFAULT = "vote.allowRevoteDefault";

    // === 提案参数 ===
    public static final String KEY_PROPOSAL_MIN_AGE_DAYS = "proposal.minRegisterDays";
    public static final String KEY_PROPOSAL_REQUIRE_TODAY_LOGIN = "proposal.requireTodayLogin";
    public static final String KEY_PROPOSAL_MAX_PENDING = "proposal.maxPendingPerUser";
    public static final String KEY_PROPOSAL_MAX_ACTIVE = "proposal.maxActivePerUser";
    public static final String KEY_PROPOSAL_APPROVE_DAYS = "proposal.defaultApproveDays";
    public static final String KEY_PROPOSAL_MAX_TITLE = "proposal.maxTitleLength";
    public static final String KEY_PROPOSAL_MAX_DESC = "proposal.maxDescriptionLength";

    // === 风控 ===
    public static final String KEY_RISK_ENABLED = "risk.enabled";
    public static final String KEY_RISK_VOTE_WINDOW_SECONDS = "risk.vote.windowSeconds";
    public static final String KEY_RISK_VOTE_WINDOW_MAX = "risk.vote.windowMax";
    public static final String KEY_RISK_VOTE_DAILY_QUOTA = "risk.vote.dailyQuota";
    public static final String KEY_RISK_VOTE_COOLDOWN = "risk.vote.cooldownSeconds";
    public static final String KEY_RISK_PROPOSE_DAILY_QUOTA = "risk.propose.dailyQuota";
    public static final String KEY_RISK_PROPOSE_COOLDOWN = "risk.propose.cooldownSeconds";
    public static final String KEY_RISK_IP_DAILY_QUOTA = "risk.ip.dailyQuota";
    public static final String KEY_RISK_IP_BLACKLIST = "risk.ip.blacklist";
    public static final String KEY_RISK_REQUIRE_SAME_IP = "risk.ip.pinVoter";

    private final PluginDocumentStore documents;
    private final JsonSupport json;

    public SettingsService(PluginDocumentStore documents, JsonSupport json) {
        this.documents = documents;
        this.json = json;
    }

    private Map<String, Object> raw() {
        return documents.findById(COLLECTION, DOC_ID).orElse(Map.of());
    }

    // === 强类型读取 ===

    public boolean enabled() {
        return bool(KEY_ENABLED, true);
    }

    public boolean proposalsEnabled() {
        return bool(KEY_PROPOSALS_ENABLED, true);
    }

    public boolean resultsBeforeEndDefault() {
        return bool(KEY_RESULTS_BEFORE_END, true);
    }

    public boolean showVoterNamesDefault() {
        return bool(KEY_VOTER_NAMES, false);
    }

    public int maxOptions() {
        return integer(KEY_MAX_OPTIONS, 20, 2, 100);
    }

    public int minOptions() {
        return integer(KEY_MIN_OPTIONS, 2, 2, 100);
    }

    public int maxOptionTextLength() {
        return integer(KEY_MAX_OPTION_TEXT, 200, 10, 2000);
    }

    public int defaultDurationDays() {
        return integer(KEY_DEFAULT_DURATION_DAYS, 7, 1, 365);
    }

    public boolean allowRevoteDefault() {
        return bool(KEY_ALLOW_REVOTE_DEFAULT, false);
    }

    public int proposalMinRegisterDays() {
        return integer(KEY_PROPOSAL_MIN_AGE_DAYS, 180, 0, 3650);
    }

    public boolean proposalRequireTodayLogin() {
        return bool(KEY_PROPOSAL_REQUIRE_TODAY_LOGIN, true);
    }

    public int proposalMaxPending() {
        return integer(KEY_PROPOSAL_MAX_PENDING, 2, 0, 100);
    }

    public int proposalMaxActive() {
        return integer(KEY_PROPOSAL_MAX_ACTIVE, 2, 0, 100);
    }

    public int proposalApproveDays() {
        return integer(KEY_PROPOSAL_APPROVE_DAYS, 7, 1, 90);
    }

    public int proposalMaxTitleLength() {
        return integer(KEY_PROPOSAL_MAX_TITLE, 80, 5, 200);
    }

    public int proposalMaxDescriptionLength() {
        return integer(KEY_PROPOSAL_MAX_DESC, 800, 10, 5000);
    }

    public boolean riskEnabled() {
        return bool(KEY_RISK_ENABLED, true);
    }

    public int riskVoteWindowSeconds() {
        return integer(KEY_RISK_VOTE_WINDOW_SECONDS, 60, 1, 86400);
    }

    public int riskVoteWindowMax() {
        return integer(KEY_RISK_VOTE_WINDOW_MAX, 10, 1, 10000);
    }

    public int riskVoteDailyQuota() {
        return integer(KEY_RISK_VOTE_DAILY_QUOTA, 0, 0, 100000);
    }

    public int riskVoteCooldownSeconds() {
        return integer(KEY_RISK_VOTE_COOLDOWN, 0, 0, 86400);
    }

    public int riskProposeDailyQuota() {
        return integer(KEY_RISK_PROPOSE_DAILY_QUOTA, 5, 0, 1000);
    }

    public int riskProposeCooldownSeconds() {
        return integer(KEY_RISK_PROPOSE_COOLDOWN, 30, 0, 86400);
    }

    public int riskIpDailyQuota() {
        return integer(KEY_RISK_IP_DAILY_QUOTA, 5, 0, 10000);
    }

    public List<String> riskIpBlacklist() {
        return DocValues.stringList(raw(), KEY_RISK_IP_BLACKLIST);
    }

    public boolean riskPinVoter() {
        return bool(KEY_RISK_REQUIRE_SAME_IP, false);
    }

    // === 写入 ===

    /**
     * 按 schema 校验并保存。只接受 schema 里声明过的键，未知键直接拒绝，
     * 避免前端拼错字段名后静默写入无意义的配置。
     */
    public Map<String, Object> update(Map<String, Object> patch) {
        if (patch == null || patch.isEmpty()) {
            throw new IllegalArgumentException("没有需要保存的设置项");
        }
        Map<String, Object> current = new LinkedHashMap<>(raw());
        JsonNode schema = schemaNode();
        Map<String, JsonNode> fields = indexSchemaFields(schema);
        for (Map.Entry<String, Object> entry : patch.entrySet()) {
            JsonNode field = fields.get(entry.getKey());
            if (field == null) {
                throw new IllegalArgumentException("未知的设置项：" + entry.getKey());
            }
            current.put(entry.getKey(), coerce(entry.getKey(), field, entry.getValue()));
        }
        documents.save(COLLECTION, DOC_ID, current);
        return current;
    }

    /** 当前生效值（schema 默认值 + 已保存值合并后返回，前端据此渲染表单）。 */
    public Map<String, Object> effective() {
        Map<String, Object> values = new LinkedHashMap<>();
        Map<String, Object> stored = raw();
        for (Map.Entry<String, JsonNode> field : indexSchemaFields(schemaNode()).entrySet()) {
            Object value = stored.containsKey(field.getKey()) ? stored.get(field.getKey()) : defaultOf(field.getValue());
            if (value != null) {
                values.put(field.getKey(), value);
            }
        }
        return values;
    }

    /** Plain Map so the host wraps it as {code:200,data}; the admin client rejects unwrapped bodies. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> schema() {
        return json.read(json.write(schemaNode()), Map.class);
    }

    // === 内部 ===

    private boolean bool(String key, boolean fallback) {
        return DocValues.bool(raw(), key, fallback);
    }

    private int integer(String key, int fallback, int min, int max) {
        int value = DocValues.integerOr(raw(), key, fallback);
        return Math.max(min, Math.min(max, value));
    }

    private JsonNode schemaNode() {
        try (var stream = getClass().getResourceAsStream("/settings-schema.json")) {
            if (stream == null) {
                throw new IllegalStateException("缺少 settings-schema.json");
            }
            return json.readTree(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        catch (java.io.IOException e) {
            throw new IllegalStateException("读取设置 schema 失败：" + e.getMessage(), e);
        }
    }

    private Map<String, JsonNode> indexSchemaFields(JsonNode schema) {
        Map<String, JsonNode> fields = new LinkedHashMap<>();
        JsonNode sections = schema.path("sections");
        if (sections.isArray()) {
            for (JsonNode section : sections) {
                for (JsonNode field : section.path("fields")) {
                    String key = field.path("key").asText("");
                    if (!key.isBlank()) {
                        fields.put(key, field);
                    }
                }
            }
        }
        return fields;
    }

    private static Object defaultOf(JsonNode field) {
        JsonNode value = field.get("default");
        if (value == null || value.isNull()) {
            return switch (field.path("type").asText("text")) {
                case "switch" -> true;
                case "number" -> 0;
                case "tags" -> new ArrayList<String>();
                default -> "";
            };
        }
        return toJava(value);
    }

    private static Object toJava(JsonNode value) {
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        if (value.isIntegralNumber()) {
            return value.asInt();
        }
        if (value.isNumber()) {
            return value.asDouble();
        }
        if (value.isArray()) {
            List<String> items = new ArrayList<>();
            value.forEach(item -> items.add(item.asText("")));
            return items;
        }
        return value.asText("");
    }

    private Object coerce(String key, JsonNode field, Object value) {
        String type = field.path("type").asText("text");
        switch (type) {
            case "switch" -> {
                if (value instanceof Boolean b) {
                    return b;
                }
                return Boolean.parseBoolean(String.valueOf(value));
            }
            case "number" -> {
                int number;
                try {
                    number = value instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(value).trim());
                }
                catch (NumberFormatException e) {
                    throw new IllegalArgumentException("设置项 " + key + " 需要整数");
                }
                int min = field.has("min") ? field.get("min").asInt() : Integer.MIN_VALUE;
                int max = field.has("max") ? field.get("max").asInt() : Integer.MAX_VALUE;
                if (number < min || number > max) {
                    throw new IllegalArgumentException("设置项 " + key + " 超出允许范围 " + min + "~" + max);
                }
                return number;
            }
            case "tags" -> {
                List<String> values = new ArrayList<>();
                if (value instanceof List<?> list) {
                    for (Object item : list) {
                        if (item != null && !String.valueOf(item).isBlank()) {
                            values.add(String.valueOf(item).trim());
                        }
                    }
                }
                else if (value != null) {
                    for (String item : String.valueOf(value).split("[,\\s]+")) {
                        if (!item.isBlank()) {
                            values.add(item.trim());
                        }
                    }
                }
                return values;
            }
            case "select" -> {
                String text = value == null ? "" : String.valueOf(value).trim();
                JsonNode options = field.path("options");
                if (options.isArray() && options.size() > 0) {
                    boolean allowed = false;
                    for (JsonNode option : options) {
                        if (text.equals(option.path("value").asText(""))) {
                            allowed = true;
                            break;
                        }
                    }
                    if (!allowed) {
                        throw new IllegalArgumentException("设置项 " + key + " 的取值不在可选范围内");
                    }
                }
                return text;
            }
            default -> {
                String text = value == null ? "" : String.valueOf(value);
                int max = field.has("maxLength") ? field.get("maxLength").asInt() : 0;
                if (max > 0 && text.length() > max) {
                    throw new IllegalArgumentException("设置项 " + key + " 超过最大长度 " + max);
                }
                return text;
            }
        }
    }
}
