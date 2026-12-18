package online.yudream.base.plugin.registrationprovision.api;

/** A provisioned primary is checked against its current site review on every admission. */
public interface WebsitePrimaryAdmission {
    enum Decision { UNKNOWN, APPROVED, DENIED }
    Decision decision(String playerName, String authenticatedUuid);

    /** 因「须在 QQ 群内」而不能进服时给玩家看的原因；没有开启该要求或可以进服时为空。 */
    default java.util.Optional<String> entryRefusal(String authenticatedUuid) {
        return java.util.Optional.empty();
    }
}
