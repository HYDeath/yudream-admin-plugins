package online.yudream.base.plugin.mcguild.domain.valobj;

import java.util.List;
import java.util.Locale;

/**
 * 公会 LOGO 上传的硬约束。
 *
 * <p>尺寸与类型都是「先看字节再解码」：Content-Type 由浏览器给出、不可信，
 * 因此按魔数识别真实格式，并限制字节数，避免 PNG 炸弹把宿主内存打满。</p>
 */
public record LogoRules(
        int maxBytes,
        int maxPixels,
        long maxPixelCount,
        List<String> allowedTypes
) {

    /** 默认上限 2 MB：公会 LOGO 是展示用小图，超过这个体积没有实际收益。 */
    public static final int DEFAULT_MAX_BYTES = 2 * 1024 * 1024;
    /** 落盘边长上限：统一压缩到 256px，官网页与后台列表都用这一份。 */
    public static final int DEFAULT_MAX_PIXELS = 256;
    /** 像素总量上限，防「宽度 30000 × 高度 2」这类解码炸弹。 */
    public static final long DEFAULT_MAX_PIXEL_COUNT = 16_000_000L;

    public static final String PNG = "image/png";
    public static final String JPEG = "image/jpeg";
    public static final String WEBP = "image/webp";

    public LogoRules {
        if (maxBytes <= 0) {
            maxBytes = DEFAULT_MAX_BYTES;
        }
        if (maxPixels <= 0) {
            maxPixels = DEFAULT_MAX_PIXELS;
        }
        if (maxPixelCount <= 0) {
            maxPixelCount = DEFAULT_MAX_PIXEL_COUNT;
        }
        allowedTypes = normalizeTypes(allowedTypes);
    }

    public static LogoRules defaults() {
        return new LogoRules(DEFAULT_MAX_BYTES, DEFAULT_MAX_PIXELS, DEFAULT_MAX_PIXEL_COUNT,
                List.of(PNG, JPEG, WEBP));
    }

    public boolean allows(String detectedType) {
        return detectedType != null && allowedTypes.contains(detectedType.trim().toLowerCase(Locale.ROOT));
    }

    public String allowedTypesText() {
        return String.join("/", allowedTypes);
    }

    private static List<String> normalizeTypes(List<String> types) {
        if (types == null || types.isEmpty()) {
            return List.of(PNG, JPEG);
        }
        return types.stream()
                .filter(type -> type != null && !type.isBlank())
                .map(type -> type.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
    }
}
