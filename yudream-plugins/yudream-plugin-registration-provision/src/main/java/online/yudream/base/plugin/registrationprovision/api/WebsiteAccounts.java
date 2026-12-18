package online.yudream.base.plugin.registrationprovision.api;

import java.util.Optional;

/** 官网账号资格（入群审批与进服校验用，只读）。查不到数据来源时一律抛异常，调用方不得当作「未通过」。 */
public interface WebsiteAccounts {
    /** APPROVED 审核已通过且可用；NOT_APPROVED 未提交或未通过审核；RESTRICTED 账号风控限制；DISABLED 账号停用或不存在。 */
    enum Standing { APPROVED, NOT_APPROVED, RESTRICTED, DISABLED }

    /** knownSince：开通主号的时间，未开通时为审核记录的时间，都没有时为 0。 */
    record Account(String owner, Standing standing, long knownSince) {}

    Account account(String owner);

    /** 游戏档案所属的官网账号；不是官网角色时为空。 */
    Optional<String> ownerOf(String profileUuid);
}
