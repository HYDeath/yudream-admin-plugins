package online.yudream.base.plugin.invitation.application;

import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 邀请码的格式、归一化与禁用词。 */
final class CodeRules {
    static final String FORMAT = "邀请码需为 4–10 位中文、英文或数字";
    private static final Pattern VALID = Pattern.compile("[\\u4e00-\\u9fa5A-Za-z0-9]{4,10}");
    private static final int MAX_INPUT = 64;
    /** 去掉 0/O、1/I/L 等易混字符。 */
    private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final int GENERATED_LENGTH = 8;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 出现在任意位置都拒绝：官方身份、服务器名称。 */
    private static final List<String> RESERVED = List.of(
            "admin", "moderator", "operator", "official", "system", "console", "yudream", "yaoguang",
            "官方", "管理", "管服", "服主", "腐竹", "客服", "系统", "系統", "站长", "群主", "版主", "运营", "工作人员",
            "天工司", "璇玑", "瑶光", "审核员", "充值", "代充");
    /** 太短、按包含判断会误伤（model、shop），只在整体等于该词或后接数字时拒绝。 */
    private static final Pattern RESERVED_WHOLE = Pattern.compile("(?:gm|op|mod|owner|root|staff|server|null|undefined)[0-9]*");
    private static final List<String> OFFENSIVE = List.of(
            "fuck", "shit", "bitch", "cunt", "nigger", "nigga", "faggot", "whore", "porn", "nazi", "hitler",
            "caonima", "nmsl", "cnmd", "shabi",
            "傻逼", "傻比", "傻屄", "煞笔", "沙比", "操你", "草你", "草泥马", "日你", "尼玛", "你妈", "妈逼", "贱人", "婊子", "妓女",
            "鸡巴", "强奸", "卖淫", "色情", "裸聊", "约炮", "赌博", "博彩", "毒品", "冰毒", "纳粹", "希特勒",
            "习近平", "共产党", "法轮", "六四", "台独", "港独", "藏独", "疆独");

    private CodeRules() {
    }

    /** 展示用：全角转半角并去掉首尾空白，保留玩家填写的大小写。 */
    static String display(String raw) {
        if (raw == null || raw.length() > MAX_INPUT) return "";
        return Normalizer.normalize(raw, Normalizer.Form.NFKC).strip();
    }

    /** 唯一性与查询用的键；格式不合法时为空串。 */
    static String key(String raw) {
        String value = display(raw);
        return VALID.matcher(value).matches() ? value.toLowerCase(Locale.ROOT) : "";
    }

    static boolean forbidden(String key) {
        if (RESERVED_WHOLE.matcher(key).matches()) return true;
        String folded = key.replace('0', 'o').replace('3', 'e').replace('4', 'a').replace('5', 's').replace('7', 't');
        List<String> variants = List.of(key, folded.replace('1', 'i'), folded.replace('1', 'l'));
        return variants.stream().anyMatch(text ->
                RESERVED.stream().anyMatch(text::contains) || OFFENSIVE.stream().anyMatch(text::contains));
    }

    static String generate() {
        while (true) {
            StringBuilder code = new StringBuilder(GENERATED_LENGTH);
            for (int i = 0; i < GENERATED_LENGTH; i++) code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            if (!forbidden(key(code.toString()))) return code.toString();
        }
    }
}
