package online.yudream.base.plugin.registrationprovision.api;

/** A provisioned primary is checked against its current site review on every admission. */
public interface WebsitePrimaryAdmission {
    enum Decision { UNKNOWN, APPROVED, DENIED }
    Decision decision(String playerName, String authenticatedUuid);
}
