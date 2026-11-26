package online.yudream.plugin.aichatbot.application.dto;

import java.util.HashSet;
import java.util.List;

/** 一项任务的首选模型与有序备用模型；空首选沿用该任务原有的宿主默认配置。 */
public record AiChatbotModelPolicy(String providerCode, String modelCode, List<Model> fallbackModels) {
    public static final int MAX_FALLBACKS = 10;

    public record Model(String providerCode, String modelCode) {
        public Model {
            providerCode = clean(providerCode);
            modelCode = clean(modelCode);
        }
    }

    public AiChatbotModelPolicy {
        providerCode = clean(providerCode);
        modelCode = clean(modelCode);
        fallbackModels = fallbackModels == null ? List.of() : List.copyOf(fallbackModels);
    }

    public static AiChatbotModelPolicy defaults() { return new AiChatbotModelPolicy("", "", List.of()); }

    public void validate() {
        if (providerCode.length() > 100 || modelCode.length() > 100 || (providerCode.isBlank() && !modelCode.isBlank()))
            throw new IllegalArgumentException("首选模型的供应商或模型无效");
        if (fallbackModels.size() > MAX_FALLBACKS) throw new IllegalArgumentException("备用模型最多 10 个");
        var seen = new HashSet<Model>();
        seen.add(new Model(providerCode, modelCode));
        for (Model model : fallbackModels) {
            if (model.providerCode().isBlank() || model.modelCode().isBlank()
                    || model.providerCode().length() > 100 || model.modelCode().length() > 100)
                throw new IllegalArgumentException("请为每个备用模型完整选择供应商和模型");
            if (!seen.add(model)) throw new IllegalArgumentException("模型列表不能重复选择同一个供应商和模型");
        }
    }

    private static String clean(String value) { return value == null ? "" : value.trim(); }
}
