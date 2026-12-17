package com.abluepoint.summer.sample.family;

import java.time.Instant;
import java.util.List;
import org.springframework.security.core.Authentication;

/** Administrative reads include account names, which are not part of the household directory. */
public interface PlatformFamilies {
    record Row(String tenantId, String name, String status, String owner, String ownerName,
               boolean ownerActive, int memberCount, long version, Instant createdAt) {}
    record Account(String username, String displayName) {}
    record MemberView(String username, FamilyService.Person person) {}
    record Create(String name, String owner) {}
    record Edit(long version, String name, String status) {}
    record Owner(long version, String memberId) {}

    List<Row> list(Authentication actor);
    List<Account> candidates(Authentication actor, String query);
    List<MemberView> members(Authentication actor, String tenant);
    FamilyService.Result create(Authentication actor, Create input, String key);
    FamilyService.Result update(Authentication actor, String tenant, Edit edit);
    FamilyService.Result owner(Authentication actor, String tenant, Owner owner);
}
