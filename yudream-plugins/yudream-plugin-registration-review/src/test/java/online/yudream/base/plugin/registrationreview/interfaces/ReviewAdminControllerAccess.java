package online.yudream.base.plugin.registrationreview.interfaces;

import java.util.Map;
import online.yudream.base.plugin.registrationreview.application.ReviewService;

/** 测试访问包内的响应组装。 */
public final class ReviewAdminControllerAccess {
    private ReviewAdminControllerAccess() {
    }

    public static Map<String, Object> decision(ReviewService.Decision decision) {
        return ReviewAdminController.decision(decision);
    }
}
