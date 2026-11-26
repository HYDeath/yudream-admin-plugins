package online.yudream.plugin.aichatbot.application.service;

import java.util.ArrayList;
import java.util.List;

/**
 * 出站前的“像人一样”合并：短句、未说完的半句、同一段里的补充说明合并成一个气泡，
 * 只有话题切换、单独表情或明显较长的段落才保留分条，避免群聊刷屏。
 */
final class AiChatbotReplyMerger {
    static final int SINGLE_BUBBLE_CHARS = 60;
    static final int MERGED_BUBBLE_CHARS = 120;
    /** 一个气泡最多三句；整轮再受单轮条数上限约束，避免一口气刷屏。 */
    static final int SENTENCES_PER_BUBBLE = 3;

    private AiChatbotReplyMerger() { }

    static List<String> merge(List<String> messages) {
        if (messages == null || messages.size() < 2) return messages == null ? List.of() : List.copyOf(messages);
        var merged = new ArrayList<String>();
        var sentences = new ArrayList<Integer>();
        for (String raw : messages) {
            String current = raw == null ? "" : raw.strip();
            if (current.isBlank()) continue;
            int cost = sentences(current);
            if (merged.isEmpty() || !joinable(merged.getLast(), current)
                    || sentences.getLast() + cost > SENTENCES_PER_BUBBLE) {
                merged.add(current);
                sentences.add(cost);
                continue;
            }
            merged.set(merged.size() - 1, combine(merged.getLast(), current));
            sentences.set(sentences.size() - 1, sentences.getLast() + cost);
        }
        return List.copyOf(merged);
    }

    /** 两条都足够短，或前一条明显没说完（没有句末标点）时合并；单独表情、引用或前缀标记保持独立。 */
    private static boolean joinable(String previous, String next) {
        if (hasStandaloneMarker(previous) || hasStandaloneMarker(next)) return false;
        // 带换行的段落是模型有意分段（如列表、对照说明），保持原样而不是压进同一气泡。
        if (previous.indexOf('\n') >= 0 || next.indexOf('\n') >= 0) return false;
        int previousLength = length(previous);
        int nextLength = length(next);
        if (previousLength + nextLength <= SINGLE_BUBBLE_CHARS) return true;
        if (previousLength + nextLength > MERGED_BUBBLE_CHARS) return false;
        return !endsSentence(previous) && !startsWithMarker(next);
    }

    private static boolean hasStandaloneMarker(String text) {
        String value = text.strip();
        if (value.startsWith("[[") && value.endsWith("]]") && value.indexOf("]]") == value.length() - 2) return true;
        return value.startsWith("[CQ:reply") || value.startsWith("[CQ:at");
    }

    private static boolean startsWithMarker(String text) {
        String value = text.strip();
        return value.startsWith("[CQ:") || value.startsWith("[[");
    }

    private static String combine(String previous, String next) {
        String left = previous.strip();
        String right = next.strip();
        if (endsSentence(left) || right.startsWith("[CQ:")) return left + right;
        if (needsSpace(left, right)) return left + " " + right;
        return left + right;
    }

    private static boolean needsSpace(String left, String right) {
        if (left.isEmpty() || right.isEmpty()) return false;
        char a = left.charAt(left.length() - 1);
        char b = right.charAt(0);
        return Character.isLetterOrDigit(a) && a < 0x2E80 && Character.isLetterOrDigit(b) && b < 0x2E80;
    }

    private static boolean endsSentence(String text) {
        String value = text.strip();
        if (value.isEmpty()) return false;
        char last = value.charAt(value.length() - 1);
        return "。！？!?…~～".indexOf(last) >= 0 || value.endsWith("...)") || value.endsWith("……");
    }

    private static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    private static int sentences(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ("。！？!?".indexOf(c) >= 0) count++;
        }
        return Math.max(1, count);
    }
}
