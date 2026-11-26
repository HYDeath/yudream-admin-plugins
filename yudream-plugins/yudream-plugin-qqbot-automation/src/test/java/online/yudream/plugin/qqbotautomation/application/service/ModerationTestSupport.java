package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.base.plugin.spi.system.messaging.*;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.spi.system.security.PluginSecurityService;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiFunction;

final class ModerationTestSupport {
    final MemoryDocuments documents = new MemoryDocuments();
    final AutomationPolicyService policies = new AutomationPolicyService(documents);
    final List<Invocation> invocations = new ArrayList<>();
    final List<PluginMessageRequest> messages = new ArrayList<>();
    boolean official = true;
    CompletionStage<PluginAiChatResponse> ai = CompletableFuture.completedFuture(new PluginAiChatResponse("ALLOW", List.of()));
    BiFunction<String, Map<String, Object>, CompletionStage<Map<String, Object>>> raw = (method, payload) -> CompletableFuture.completedFuture(Map.of());
    final FrameworkServices framework;

    ModerationTestSupport() {
        var messaging = proxy(PluginMessagingService.class, (method, args) -> switch (method) {
            case "connections" -> List.of(new PluginMessagingConnection("connection-a", "Bot", "qq", "bot", official ? "official" : "milky"));
            case "send" -> {
                messages.add((PluginMessageRequest) args[0]);
                yield CompletableFuture.completedFuture(new PluginMessageResult(List.of("reply"), false, false));
            }
            default -> null;
        });
        var rawService = proxy(PluginMessagingRawService.class, (method, args) -> {
            @SuppressWarnings("unchecked") var payload = (Map<String, Object>) args[2];
            invocations.add(new Invocation(args[0].toString(), args[1].toString(), Map.copyOf(payload)));
            return raw.apply(args[1].toString(), payload);
        });
        var aiService = proxy(PluginAiService.class, (method, args) -> ai);
        var security = proxy(PluginSecurityService.class, (method, args) -> "hasPermission".equals(method)
                && args[0] instanceof PluginPrincipal principal && principal.hasPermission(args[1].toString()));
        framework = proxy(FrameworkServices.class, (method, args) -> switch (method) {
            case "messaging" -> messaging;
            case "messagingRaw" -> rawService;
            case "ai" -> aiService;
            case "documents" -> documents;
            case "security" -> security;
            default -> null;
        });
    }

    MuteCommandService commands() { return new MuteCommandService(policies, framework, new GroupModerationService(framework), documents); }

    void commandPolicy() {
        documents.save("automation-policy-default", "connection-a", Map.of("muteCommandEnabled", true,
                "muteCommandLevels", List.of(Map.of("level", 1, "minSeconds", 7, "maxSeconds", 7), Map.of("level", 2, "minSeconds", 10, "maxSeconds", 20))));
    }

    PluginEvent event(String scene, String messageId, List<String> mentions) {
        return new PluginEvent("", "message_receive", "milky", "operator", "777", "", null, "禁言",
                Map.of("mentions", mentions, "msg_id", messageId, "message_scene", scene), "message_receive",
                Map.of("message_scene", scene, "group_id", "777"), "connection-a", "bot", messageId);
    }

    record Invocation(String connectionId, String method, Map<String, Object> payload) { }

    @SuppressWarnings("unchecked")
    private <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, a) -> handler.apply(m.getName(), a));
    }

    static final class MemoryDocuments implements PluginDocumentStore {
        private final Map<String, Map<String, Object>> data = new LinkedHashMap<>();
        @Override public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
            data.put(collection + ":" + id, new LinkedHashMap<>(document)); return document;
        }
        @Override public Optional<Map<String, Object>> findById(String collection, String id) { return Optional.ofNullable(data.get(collection + ":" + id)); }
        @Override public List<Map<String, Object>> findAll(String collection, int page, int size) {
            return data.entrySet().stream().filter(e -> e.getKey().startsWith(collection + ":")).map(Map.Entry::getValue).skip((long) (page - 1) * size).limit(size).toList();
        }
        @Override public List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) {
            return findAll(collection, 1, Integer.MAX_VALUE).stream().filter(e -> Objects.equals(e.get(field), value)).skip((long) (page - 1) * size).limit(size).toList();
        }
        @Override public long count(String collection) { return findAll(collection, 1, Integer.MAX_VALUE).size(); }
        @Override public void delete(String collection, String id) { data.remove(collection + ":" + id); }
    }
}
