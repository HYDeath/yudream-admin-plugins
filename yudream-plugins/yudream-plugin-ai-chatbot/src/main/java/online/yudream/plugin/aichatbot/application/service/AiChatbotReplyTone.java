package online.yudream.plugin.aichatbot.application.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 去掉模型习惯性的“自我贬低式免责”：群友问玩法或配置时，能查到的直接说，
 * 不要把“别照我记的写”“我不保证”“以公告为准”这类话术丢给群友。
 * 只处理带第一人称记忆或担保表述的句子，正常的来源说明保持不动。
 */
final class AiChatbotReplyTone {
    /** 一句里出现就必须整句删掉：把责任推给公告或强调自己记不准。 */
    private static final Pattern WHOLE_SENTENCE = Pattern.compile(
            "(?:别|不要)(?:照|按)(?:我|着)?(?:说|记)?的?(?:写|来|说)"
                    + "|我(?:自己)?记(?:得)?的?(?:不一定|未必|不准|不全|有误|有偏差)"
                    + "|以(?:我|自己的)记忆为准|凭我记(?:得)?的|我记不清"
                    + "|具体(?:指令|细节|规则|流程|命令)?以(?:群)?公告(?:和|及|或)?(?:官网)?(?:的)?(?:Wiki|wiki|维基)?(?:为准)?",
            Pattern.CASE_INSENSITIVE);
    /** 只删这一小段，保留同一句里真正有用的信息。 */
    private static final Pattern CLAUSE = Pattern.compile(
            "我(?:自己)?(?:可能)?记(?:得)?(?:的)?(?:不一定|未必|不准|不全|有误|有偏差)"
                    + "|我不(?:太)?(?:确定|保证|敢保证)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SENTENCE = Pattern.compile("[^。！？!?\\n]+[。！？!?]?");

    private AiChatbotReplyTone() { }

    static List<String> clean(List<String> messages) {
        if (messages == null || messages.isEmpty()) return messages == null ? List.of() : List.copyOf(messages);
        var cleaned = new ArrayList<String>();
        for (String message : messages) {
            if (message == null) continue;
            String value = clean(message);
            if (!value.isBlank()) cleaned.add(value);
        }
        return List.copyOf(cleaned);
    }

    static String clean(String message) {
        if (message == null || message.isBlank()) return message == null ? "" : message;
        boolean hadContent = false;
        var matcher = SENTENCE.matcher(message);
        var kept = new StringBuilder();
        while (matcher.find()) {
            String sentence = matcher.group();
            if (!sentence.isBlank()) hadContent = true;
            if (WHOLE_SENTENCE.matcher(sentence).find()) continue;
            var doubt = CLAUSE.matcher(sentence);
            if (!doubt.find()) {
                kept.append(sentence);
                continue;
            }
            // 免责表达占了大半句就整句丢弃；只占一小截时（如“我不太确定，先看官网”）
            // 去掉那一截，保留后半段真正有用的信息。
            int covered = 0;
            doubt.reset();
            while (doubt.find()) covered += doubt.end() - doubt.start();
            if (covered * 2 >= sentence.strip().length()) continue;
            String remainder = doubt.reset().replaceAll("").replaceAll("^[，,、;；\\s]+", "").strip();
            if (remainder.length() >= 4) kept.append(remainder);
        }
        String value = kept.toString().strip();
        // 删掉免责句后避免留下孤立的逗号或句号。
        value = value.replaceAll("^[，,、;；\\s]+", "").replaceAll("[，,、;；\\s]+$", "");
        return value.isBlank() ? (hadContent ? "" : message.strip()) : value;
    }
}
