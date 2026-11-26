package online.yudream.plugin.qqbotautomation.application.dto;

/** 仅保存成员身份与时间，不保存群消息正文。时间字段为 epoch millis。 */
public record ActivityMemberState(String id, String groupKey, String connectionId, String channelId,
                                  String userId, String nickname, String alias, boolean present,
                                  long firstObservedAt, long lastSeenAt, String lastSeenSource) { }
