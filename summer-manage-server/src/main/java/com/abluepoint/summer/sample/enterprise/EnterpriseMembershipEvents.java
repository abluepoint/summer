package com.abluepoint.summer.sample.enterprise;

/** Synchronous changes used to serialize membership updates and authorization revision updates. */
public final class EnterpriseMembershipEvents {
    private EnterpriseMembershipEvents() {}

    public record AuthorizationChanging(String enterpriseId, String memberId, boolean lockOnly) {}
    public record MembershipStatusChanging(String enterpriseId, String memberId) {}
}
