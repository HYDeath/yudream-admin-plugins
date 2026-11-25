package online.yudream.plugin.qqrobot.domain;

import java.time.Instant;
import java.util.Map;

public record BindingRecord(
        String id,
        String socialId,
        String socialName,
        String playerName,
        String serverId,
        String groupId,
        String connectionId,
        Instant boundAt,
		String protocol,
		String playerUuid
) {
	public BindingRecord(String id, String socialId, String socialName, String playerName,
			String serverId, String groupId, String connectionId, Instant boundAt, String protocol) {
		this(id, socialId, socialName, playerName, serverId, groupId, connectionId, boundAt, protocol, "");
	}
	public BindingRecord(String id, String socialId, String socialName, String playerName,
			String serverId, String groupId, String connectionId, Instant boundAt) {
		this(id, socialId, socialName, playerName, serverId, groupId, connectionId, boundAt, "");
	}

	/** Legacy scoped records require the original scope; never infer OpenID type from digits. */
	public boolean ownedBy(String social, String incomingProtocol, String connection, String group) {
		if (!socialId.equals(social)) return false;
		String incoming = incomingProtocol == null ? "" : incomingProtocol;
		String stored = protocol == null ? "" : protocol;
		boolean exactScope = connectionId.equals(connection == null ? "" : connection)
				&& groupId.equals(group == null ? "" : group);
		if (stored.isBlank()) {
			return connectionId.isBlank() && groupId.isBlank()
					? !"official".equalsIgnoreCase(incoming) : exactScope;
		}
		return stored.equalsIgnoreCase(incoming)
				&& (!"official".equalsIgnoreCase(stored) || exactScope);
	}
    /** Compatibility constructor for records written before group-aware card rules. */
    public BindingRecord(String id, String socialId, String socialName, String playerName,
                         String serverId, Instant boundAt) {
        this(id, socialId, socialName, playerName, serverId, "", "", boundAt);
    }
    public static String key(String socialId, String playerName) {
        return socialId.trim() + ":" + playerName.trim().toLowerCase(java.util.Locale.ROOT);
    }

    public Map<String, Object> toDocument() {
        return Map.of(
                "id", id,
                "socialId", socialId,
                "socialName", socialName == null ? "" : socialName,
                "playerName", playerName,
                "serverId", serverId == null ? "" : serverId,
                "groupId", groupId == null ? "" : groupId,
                "connectionId", connectionId == null ? "" : connectionId,
				"protocol", protocol == null ? "" : protocol,
				"playerUuid", playerUuid,
                "boundAt", boundAt.toString()
        );
    }

    public static BindingRecord fromDocument(Map<String, Object> document) {
        return new BindingRecord(
                String.valueOf(document.get("id")),
                String.valueOf(document.get("socialId")),
                String.valueOf(document.getOrDefault("socialName", "")),
                String.valueOf(document.get("playerName")),
                String.valueOf(document.getOrDefault("serverId", "")),
                String.valueOf(document.getOrDefault("groupId", "")),
                String.valueOf(document.getOrDefault("connectionId", "")),
                Instant.parse(String.valueOf(document.getOrDefault("boundAt", Instant.now().toString()))),
				String.valueOf(document.getOrDefault("protocol", "")),
				String.valueOf(document.getOrDefault("playerUuid", ""))
        );
    }
}
