package online.yudream.plugin.aichatbot.application.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotKnowledge.*;

import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.*;

/** 持久事实、范围隔离、人工锁定、删除屏蔽及带别称/关系扩展的检索。 */
public final class AiChatbotKnowledgeService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ENTRIES = "knowledge-entry", BLOCKS = "knowledge-block", SETTINGS = "knowledge-settings";
    public static final Set<String> KINDS = Set.of("PERSON", "MEME", "THING", "KNOWLEDGE", "GROUP", "OTHER");
    public static final Set<String> STATUSES = Set.of("ACTIVE", "PENDING", "CONFLICT");
    private final PluginDocumentStore documents;
    private volatile AiChatbotKnowledgeIndexService indexes;

    public AiChatbotKnowledgeService(PluginDocumentStore documents) { this.documents = documents; }
    public void configureIndexes(AiChatbotKnowledgeIndexService value) { indexes = value; }

    public GroupSettings settings(String connection, String channel) {
        String key = groupKey(connection, channel);
        return documents.findById(SETTINGS, key).map(row -> readSettings(row, GroupSettings.class))
                .orElseGet(() -> GroupSettings.defaults(connection, channel));
    }

    public synchronized GroupSettings settings(GroupSettings value) {
        if (value == null) throw new IllegalArgumentException("群记忆设置不能为空");
        String key = groupKey(value.connectionId(), value.channelId());
        range(value.intervalMinutes(), 1, 1440, "整理间隔"); range(value.batchSize(), 1, 100, "每批消息数");
        range(value.recallLimit(), 1, 20, "召回条数");
        documents.save(SETTINGS, key, map(value)); return value;
    }

    public Page page(String connection, String channel, String query, String kind, String status, int page, int size) {
        String scope = scopeKey(connection, channel);
        if (!safe(kind).isEmpty() && !KINDS.contains(kind)) throw new IllegalArgumentException("对象类型无效");
        if (!safe(status).isEmpty() && !STATUSES.contains(status)) throw new IllegalArgumentException("记忆状态无效");
        int p = Math.max(1, page), s = Math.clamp(size, 1, 100); String q = normalized(query);
        var rows = entries(scope).stream().filter(e -> safe(kind).isEmpty() || kind.equals(e.kind()))
                .filter(e -> safe(status).isEmpty() || status.equals(e.status()))
                .filter(e -> q.isEmpty() || searchable(e).contains(q))
                .sorted(Comparator.comparingLong(Entry::updatedAt).reversed().thenComparing(Entry::id)).toList();
        return new Page(rows.stream().skip((long) (p - 1) * s).limit(s).toList(), rows.size());
    }

    public Entry get(String id) {
        return documents.findById(ENTRIES, text(id, 100, "记忆标识", true)).map(this::entry)
                .orElseThrow(() -> new IllegalArgumentException("记忆不存在"));
    }

    public synchronized Entry save(Save value, String actor) {
        if (value == null) throw new IllegalArgumentException("记忆不能为空");
        String connection = safe(value.connectionId()), channel = safe(value.channelId()); scopeKey(connection, channel);
        Entry old = safe(value.id()).isEmpty() ? null : get(value.id());
        if (old != null) {
            if (!old.connectionId().equals(connection) || !old.channelId().equals(channel)) throw new IllegalArgumentException("不能移动记忆范围");
            if (old.revision() != value.revision()) throw new IllegalArgumentException("记忆已更新，请重新读取后再保存");
        }
        long now = System.currentTimeMillis();
        Entry next = validate(new Entry(old == null ? UUID.randomUUID().toString() : old.id(), connection, channel,
                value.subject(), value.kind(), value.aliases(), value.relation(), value.content(), value.relatedSubject(),
                value.context(), old == null ? "MANUAL" : old.source(), old == null ? List.of() : old.evidence(),
                old == null ? 1 : old.confidence(), value.status(), value.locked(), old == null ? 1 : old.revision() + 1,
                old == null ? now : old.createdAt(), now, safe(actor)));
        // 修正后的旧断言也进入屏蔽表，防止下一批旧消息再次学回错误内容。
        if (old != null && !fingerprint(old).equals(fingerprint(next))) block(old, false);
        documents.delete(BLOCKS, fingerprint(next));
        documents.delete(BLOCKS, "FIELD:" + fieldKey(next));
        if ("ACTIVE".equals(next.status())) {
            // 人工确认同一属性的新断言时，旧的不同断言退出回答，保留来源供追溯。
            for (Entry relative : entries(scopeKey(connection, channel))) {
                if (!relative.id().equals(next.id()) && fieldKey(relative).equals(fieldKey(next))
                        && !fingerprint(relative).equals(fingerprint(next)) && "ACTIVE".equals(relative.status())) {
                    write(new Entry(relative.id(), relative.connectionId(), relative.channelId(), relative.subject(), relative.kind(), relative.aliases(),
                            relative.relation(), relative.content(), relative.relatedSubject(), relative.context(), relative.source(), relative.evidence(),
                            relative.confidence(), "CONFLICT", relative.locked(), relative.revision() + 1, relative.createdAt(), now, safe(actor)));
                }
            }
        }
        write(next); return next;
    }

    public synchronized void delete(String id, long revision, boolean preventRelearn) {
        Entry current = get(id);
        if (current.revision() != revision) throw new IllegalArgumentException("记忆已更新，请重新读取后再删除");
        if (preventRelearn) block(current, true);
        documents.delete(ENTRIES, current.id());
        dirty(scopeKey(current.connectionId(), current.channelId()));
    }

    /** 调用者必须从绑定的聊天/网页证据构造 evidence，模型无法指定范围、来源或锁定状态。 */
    public synchronized boolean remember(String connection, String channel, String subject, String kind,
            List<String> aliases, String relation, String content, String relatedSubject, String context,
            String source, List<Evidence> evidence, double confidence, boolean observation) {
        if (!Set.of("CHAT", "WEB").contains(source)) throw new IllegalArgumentException("自动记忆来源无效");
        if (evidence == null || evidence.isEmpty()) throw new IllegalArgumentException("自动记忆必须有来源依据");
        String scope = scopeKey(connection, channel); long now = System.currentTimeMillis();
        if (!scope.equals("PUBLIC") && !settings(connection, channel).enabled()) return false;
        Entry proposed = validate(new Entry(UUID.randomUUID().toString(), safe(connection), safe(channel), subject, kind,
                aliases, relation, content, relatedSubject, context, source, evidence, confidence,
                observation || confidence < .8 ? "PENDING" : "ACTIVE", false, 1, now, now, "AI"));
        if (documents.findById(BLOCKS, fingerprint(proposed)).isPresent() || documents.findById(BLOCKS, "FIELD:" + fieldKey(proposed)).isPresent()) return false;
        List<Entry> all = entries(scope);
        String proposedFingerprint = fingerprint(proposed), proposedField = fieldKey(proposed);
        Entry same = all.stream().filter(e -> fingerprint(e).equals(proposedFingerprint)).findFirst().orElse(null);
        if (same != null) {
            if (same.locked()) return false;
            List<Evidence> combined = new ArrayList<>(same.evidence());
            proposed.evidence().stream().filter(e -> combined.stream().noneMatch(old -> old.id().equals(e.id()) && old.text().equals(e.text())))
                    .forEach(combined::add);
            List<Evidence> bounded = combined.size() > 8 ? combined.subList(combined.size() - 8, combined.size()) : combined;
            LinkedHashSet<String> names = new LinkedHashSet<>(same.aliases()); names.addAll(proposed.aliases());
            boolean promoted = "PENDING".equals(same.status()) && "ACTIVE".equals(proposed.status()) && "AI".equals(same.updatedBy())
                    && all.stream().noneMatch(e -> !e.id().equals(same.id()) && fieldKey(e).equals(proposedField));
            write(new Entry(same.id(), same.connectionId(), same.channelId(), same.subject(), same.kind(), names.stream().limit(20).toList(),
                    same.relation(), same.content(), same.relatedSubject(), same.context(), same.source(), List.copyOf(bounded),
                    Math.max(same.confidence(), confidence), promoted ? "ACTIVE" : same.status(), false, same.revision() + 1, same.createdAt(), now, same.updatedBy()));
            return promoted;
        }
        var relatives = all.stream().filter(e -> fieldKey(e).equals(proposedField)).toList();
        if (relatives.stream().anyMatch(Entry::locked)) return false;
        // 同一对象/语境/属性的不同断言保留供核对，不用新发言覆盖旧事实。
        if (!relatives.isEmpty()) proposed = new Entry(proposed.id(), proposed.connectionId(), proposed.channelId(), proposed.subject(),
                proposed.kind(), proposed.aliases(), proposed.relation(), proposed.content(), proposed.relatedSubject(), proposed.context(),
                proposed.source(), proposed.evidence(), proposed.confidence(), "CONFLICT", false, 1, now, now, "AI");
        write(proposed); return true;
    }

    public List<Entry> search(String connection, String channel, String query, int limit) {
        GroupSettings config = settings(connection, channel);
        if (!config.enabled() || safe(query).isEmpty()) return List.of();
        List<Entry> local = entries(groupKey(connection, channel));
        List<Entry> shared = entries("PUBLIC");
        String q = normalized(query); Set<String> terms = terms(q); Set<String> subjects = new HashSet<>();
        List<Entry> available = new ArrayList<>(local); available.addAll(shared);
        available.stream().filter(e -> "ACTIVE".equals(e.status())).filter(e -> names(e).stream().anyMatch(n -> n.length() > 1 && q.contains(n)))
                .forEach(e -> { subjects.add(normalized(e.subject())); if (!e.relatedSubject().isBlank()) subjects.add(normalized(e.relatedSubject())); });
        // 一次关系扩展：例如“群主”先命中群主关系，再召回该人物的爱好与别称。
        available.stream().filter(e -> "ACTIVE".equals(e.status()) && !e.relatedSubject().isBlank())
                .filter(e -> score(e, q, terms, Set.of()) > 0).forEach(e -> subjects.add(normalized(e.relatedSubject())));
        List<Entry> active = available.stream().filter(e -> "ACTIVE".equals(e.status())).toList();
        if (active.isEmpty()) return List.of();
        List<Entry> seeds = active.stream().filter(e -> score(e, q, terms, subjects) > 0)
                .sorted(Comparator.<Entry>comparingDouble(e -> score(e, q, terms, subjects)).reversed()).limit(8).toList();
        var index = indexes;
        List<String> indexed = index == null ? List.of() : index.recall(connection, channel, query, seeds, active);
        if (!settings(connection, channel).enabled()) return List.of();
        Map<String, Double> extra = new HashMap<>();
        for (int i = 0; i < indexed.size(); i++) extra.put(indexed.get(i), 35.0 / (1 + i * .15));
        // 索引只提供候选标识；正文、范围、状态和修订以当前持久记录为准。
        return active.stream().filter(e -> score(e, q, terms, subjects) > 0 || extra.containsKey(e.id()))
                .filter(e -> current(e))
                .sorted(Comparator.<Entry>comparingDouble(e -> score(e, q, terms, subjects) + extra.getOrDefault(e.id(), 0.0) + (e.channelId().isEmpty() ? 0 : 5)).reversed()
                        .thenComparing(Comparator.comparingLong(Entry::updatedAt).reversed()))
                .limit(Math.clamp(limit, 1, 20)).toList();
    }

    public String recall(String connection, String channel, String query) {
        var hits = search(connection, channel, query, settings(connection, channel).recallLimit());
        if (hits.isEmpty()) return "";
        try {
            return JSON.writeValueAsString(hits.stream().map(e -> Map.of("id", e.id(), "scope", e.channelId().isEmpty() ? "公共网络知识" : "当前群",
                    "subject", e.subject(), "aliases", e.aliases(), "relation", e.relation(), "content", e.content(),
                    "relatedSubject", e.relatedSubject(), "context", e.context(), "confidence", e.confidence())).toList());
        } catch (Exception error) { throw new IllegalStateException("记忆编码失败", error); }
    }

    private double score(Entry e, String query, Set<String> terms, Set<String> subjects) {
        double score = subjects.contains(normalized(e.subject())) ? 15 : 0;
        for (String name : names(e)) if (name.length() > 1 && query.contains(name)) score += 30;
        String haystack = searchable(e);
        for (String term : terms) if (haystack.contains(term)) score += term.length() > 1 ? 2 : .1;
        return score;
    }
    private Set<String> terms(String text) {
        Set<String> values = new HashSet<>();
        for (String word : text.split("[^\\p{L}\\p{N}_]+")) {
            if (word.length() > 1) values.add(word);
            for (int i = 0; i + 1 < word.length(); i++) if (Character.UnicodeScript.of(word.charAt(i)) == Character.UnicodeScript.HAN) values.add(word.substring(i, i + 2));
        }
        return values;
    }
    private List<String> names(Entry e) { List<String> names = new ArrayList<>(e.aliases()); names.add(e.subject()); return names.stream().map(AiChatbotKnowledgeService::normalized).toList(); }
    private String searchable(Entry e) { return normalized(e.subject() + " " + String.join(" ", e.aliases()) + " " + e.relation() + " " + e.content() + " " + e.relatedSubject() + " " + e.context()); }
    synchronized List<Entry> entries(String scope) { return scan(ENTRIES, "scopeKey", scope).stream().map(this::entry).toList(); }
    private synchronized boolean current(Entry value) {
        return documents.findById(ENTRIES, value.id()).map(this::entry)
                .filter(e -> e.revision() == value.revision() && "ACTIVE".equals(e.status())).isPresent();
    }
    synchronized void dirty(String scope) { documents.save("knowledge-index-dirty", scope, Map.of("scopeKey", scope, "token", UUID.randomUUID().toString())); }
    synchronized void clean(String scope, String token) {
        if (documents.findById("knowledge-index-dirty", scope).map(row -> token.equals(row.get("token"))).orElse(false)) documents.delete("knowledge-index-dirty", scope);
    }
    synchronized Set<String> indexScopes() {
        Set<String> scopes = new HashSet<>();
        scan(ENTRIES, null, null).forEach(row -> scopes.add(String.valueOf(row.get("scopeKey"))));
        scan("knowledge-index-state", null, null).forEach(row -> scopes.add(String.valueOf(row.get("scopeKey"))));
        return scopes;
    }
    public List<Map<String, Object>> scan(String collection, String field, Object value) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int page = 1; ; page++) {
            var slice = field == null ? documents.findAll(collection, page, 200) : documents.findByField(collection, field, value, page, 200);
            if (slice == null || slice.isEmpty()) break;
            rows.addAll(slice); if (slice.size() < 200) break;
        }
        return rows;
    }
    private Entry entry(Map<String, Object> row) { Map<String, Object> data = new LinkedHashMap<>(row); data.remove("scopeKey"); return JSON.convertValue(data, Entry.class); }
    private void write(Entry value) { String scope = scopeKey(value.connectionId(), value.channelId()); Map<String, Object> row = map(value); row.put("scopeKey", scope); documents.save(ENTRIES, value.id(), row); dirty(scope); }
    private void block(Entry value, boolean field) {
        Map<String, Object> row = Map.of("scopeKey", scopeKey(value.connectionId(), value.channelId()), "blockedAt", System.currentTimeMillis());
        documents.save(BLOCKS, fingerprint(value), row);
        if (field) documents.save(BLOCKS, "FIELD:" + fieldKey(value), row);
    }
    private String fingerprint(Entry e) { return digest(List.of(scopeKey(e.connectionId(), e.channelId()), normalized(e.kind()), normalized(e.subject()), normalized(e.relation()), normalized(e.content()), normalized(e.relatedSubject()), normalized(e.context()))); }
    private String fieldKey(Entry e) { return digest(List.of(scopeKey(e.connectionId(), e.channelId()), normalized(e.kind()), normalized(e.subject()), normalized(e.relation()), normalized(e.context()))); }
    private Entry validate(Entry e) {
        if (!KINDS.contains(safe(e.kind())) || !STATUSES.contains(safe(e.status()))) throw new IllegalArgumentException("对象类型或记忆状态无效");
        if (!Double.isFinite(e.confidence()) || e.confidence() < 0 || e.confidence() > 1) throw new IllegalArgumentException("可信程度无效");
        List<String> aliases = e.aliases() == null ? List.of() : e.aliases().stream().map(s -> text(s, 100, "别称", true)).distinct().toList();
        if (aliases.size() > 20 || e.evidence().size() > 8) throw new IllegalArgumentException("别称或来源数量超限");
        return new Entry(e.id(), e.connectionId(), e.channelId(), text(e.subject(), 100, "对象名称", true), e.kind(), aliases,
                text(e.relation(), 80, "关系或属性", true), text(e.content(), 1200, "记忆内容", true), text(e.relatedSubject(), 100, "关联对象", false),
                text(e.context(), 200, "适用语境", false), e.source(), List.copyOf(e.evidence()), e.confidence(), e.status(), e.locked(), e.revision(), e.createdAt(), e.updatedAt(), e.updatedBy());
    }
    public static String scopeKey(String connection, String channel) {
        if (safe(connection).isEmpty() && safe(channel).isEmpty()) return "PUBLIC";
        return groupKey(connection, channel);
    }
    public static String groupKey(String connection, String channel) { return "GROUP:" + digest(List.of(text(connection, 150, "连接", true), text(channel, 150, "群聊", true))); }
    public static String digest(Object value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(value))); }
        catch (Exception error) { throw new IllegalStateException(error); }
    }
    /** 宿主文档存储补入的 id 属于存储元数据，不属于知识配置；保留其他字段的严格校验。 */
    static <T> T readSettings(Map<String, Object> document, Class<T> type) {
        var values = new LinkedHashMap<>(document);
        values.remove("id");
        return JSON.convertValue(values, type);
    }
    public static Map<String, Object> map(Object value) { return JSON.convertValue(value, new TypeReference<LinkedHashMap<String, Object>>() { }); }
    public static String safe(String value) { return value == null ? "" : value.strip(); }
    public static String normalized(String value) { return Normalizer.normalize(safe(value), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("\\s+", " "); }
    public static String text(String value, int max, String label, boolean required) { String s = safe(value); if ((required && s.isEmpty()) || s.length() > max) throw new IllegalArgumentException(label + "无效或过长"); return s; }
    public static void range(int n, int min, int max, String label) { if (n < min || n > max) throw new IllegalArgumentException(label + "必须在" + min + "到" + max + "之间"); }
}
