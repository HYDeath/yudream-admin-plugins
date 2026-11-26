package online.yudream.base.plugin.registrationreview.application;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import online.yudream.base.plugin.registrationreview.api.RegistrationRevokeListener;
import online.yudream.base.plugin.registrationreview.api.RegistrationRevokeListener.Outcome;
import online.yudream.base.plugin.registrationreview.api.RegistrationRevokeListener.Revocation;

/**
 * 撤销后的在线会话处置：逐个调用已注册的 {@link RegistrationRevokeListener}。
 *
 * <p>撤销已经落库，这里任何失败（无实现、实现抛异常、踢出下发失败）都只记录日志并汇总进报告，
 * 绝不向上抛出，保证撤销接口本身始终成功。</p>
 */
public final class RevocationEnforcer {
    private static final System.Logger LOG = System.getLogger("registration-review");
    private final Supplier<List<RegistrationRevokeListener>> listeners;

    public RevocationEnforcer(Supplier<List<RegistrationRevokeListener>> listeners) {
        this.listeners = listeners;
    }

    public Report enforce(Revocation revocation) {
        List<RegistrationRevokeListener> found;
        try {
            found = listeners == null ? List.of() : List.copyOf(listeners.get());
        }
        catch (RuntimeException | LinkageError error) {
            LOG.log(System.Logger.Level.WARNING, "撤销审核后查询下线扩展失败 user=" + revocation.userId() + ": " + error);
            return new Report(List.of(), List.of("查询下线扩展失败：" + message(error)));
        }
        if (found.isEmpty()) {
            LOG.log(System.Logger.Level.WARNING, "撤销审核后没有可用的下线扩展（qqrobot 未启用？） user=" + revocation.userId());
        }
        List<Outcome> outcomes = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (RegistrationRevokeListener listener : found) {
            try {
                Outcome outcome = listener.onRevoked(revocation);
                if (outcome != null) {
                    outcomes.add(outcome);
                    if (!outcome.failed().isEmpty()) {
                        LOG.log(System.Logger.Level.WARNING, "撤销审核后部分踢出失败 user=" + revocation.userId()
                                + " source=" + outcome.source() + " failed=" + outcome.failed());
                    }
                }
            }
            catch (RuntimeException | LinkageError error) {
                LOG.log(System.Logger.Level.WARNING, "撤销审核后踢出在线角色失败 user=" + revocation.userId()
                        + " listener=" + listener.getClass().getName() + ": " + error);
                errors.add(listener.getClass().getSimpleName() + "：" + message(error));
            }
        }
        return new Report(outcomes, errors);
    }

    private static String message(Throwable error) {
        return error.getMessage() == null || error.getMessage().isBlank()
                ? error.getClass().getSimpleName() : error.getMessage();
    }

    /** 撤销响应中的下线处置报告。 */
    public record Report(List<Outcome> outcomes, List<String> errors) {
        public Report {
            outcomes = List.copyOf(outcomes);
            errors = List.copyOf(errors);
        }

        public List<String> kicked() {
            return outcomes.stream().flatMap(outcome -> outcome.kicked().stream()).toList();
        }

        public List<String> failed() {
            List<String> all = new ArrayList<>(outcomes.stream().flatMap(outcome -> outcome.failed().stream()).toList());
            all.addAll(errors);
            return all;
        }

        /** 有实现响应、且没有任何失败条目。 */
        public boolean ok() {
            return !outcomes.isEmpty() && failed().isEmpty();
        }

        public Map<String, Object> view() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("ok", ok());
            data.put("kicked", kicked());
            data.put("failed", failed());
            data.put("listeners", outcomes.size() + errors.size());
            data.put("details", outcomes.stream().filter(outcome -> !outcome.detail().isBlank())
                    .map(outcome -> outcome.source() + "：" + outcome.detail()).toList());
            if (outcomes.isEmpty() && errors.isEmpty()) {
                data.put("warning", "没有可用的下线扩展，在线角色需等待下次进服校验");
            }
            return data;
        }
    }
}
