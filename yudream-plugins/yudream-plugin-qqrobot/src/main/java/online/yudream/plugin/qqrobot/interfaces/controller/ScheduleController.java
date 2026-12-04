package online.yudream.plugin.qqrobot.interfaces.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.qqrobot.application.service.QqRobotException;
import online.yudream.plugin.qqrobot.application.service.ScheduledMessageService;
import online.yudream.plugin.qqrobot.bootstrap.QqRobotPlugin;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** 定时群消息管理接口。 */
public class ScheduleController {
    private static final String MANAGE = QqRobotPlugin.MANAGE_PERMISSION;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ScheduledMessageService schedules;

    public ScheduleController(ScheduledMessageService schedules) {
        this.schedules = schedules;
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/schedules", permission = MANAGE)
    public PluginHttpResponse list() {
        return handle(() -> PluginHttpResponse.ok(Map.of("records", schedules.list())));
    }

    @PluginHttpEndpoint(method = "PUT", path = "/admin/schedules", permission = MANAGE)
    public PluginHttpResponse save(PluginHttpRequest request) {
        return handle(() -> {
            Map<String, Object> body;
            try {
                String raw = request.body();
                body = raw == null || raw.isBlank() ? Map.of()
                        : mapper.readValue(raw, new TypeReference<Map<String, Object>>() { });
            } catch (Exception exception) {
                throw QqRobotException.badRequest("请求体不是有效 JSON");
            }
            return PluginHttpResponse.ok(schedules.save(body));
        });
    }

    @PluginHttpEndpoint(method = "DELETE", path = "/admin/schedules/{id}", permission = MANAGE)
    public PluginHttpResponse delete(PluginHttpRequest request) {
        return handle(() -> {
            schedules.delete(segment(request, 1));
            return PluginHttpResponse.ok(Map.of("deleted", true));
        });
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/schedules/{id}/run", permission = MANAGE)
    public PluginHttpResponse run(PluginHttpRequest request) {
        return handle(() -> {
            boolean delivered;
            try {
                delivered = schedules.runNow(segment(request, 2)).get(20, TimeUnit.SECONDS);
            } catch (QqRobotException exception) {
                throw exception;
            } catch (Exception exception) {
                delivered = false;
            }
            return PluginHttpResponse.ok(Map.of("delivered", delivered));
        });
    }

    /** {@code fromEnd=1} 取最后一段；路径变量也可能被宿主放进 query。 */
    private static String segment(PluginHttpRequest request, int fromEnd) {
        List<String> values = request.query().get("id");
        if (values != null && !values.isEmpty() && !values.getFirst().isBlank()) {
            return values.getFirst();
        }
        String[] parts = request.path().split("/");
        return parts.length >= fromEnd ? parts[parts.length - fromEnd] : "";
    }

    private static PluginHttpResponse handle(Supplier<PluginHttpResponse> action) {
        try {
            return action.get();
        } catch (QqRobotException exception) {
            return PluginHttpResponse.json(exception.status(), Map.of("message", exception.getMessage()));
        } catch (RuntimeException exception) {
            return PluginHttpResponse.json(500, Map.of("message", "操作失败：" + exception.getMessage()));
        }
    }
}
