package online.yudream.base.plugin.registrationprovision.api;

public interface WebsiteRoles {
    String primaryName(String owner);
    void ensureAlt(String owner, String playerName, String gamePassword);
}
