package com.abluepoint.summer.sample.family;

import com.abluepoint.summer.sample.enterprise.CustomerTenant;
import java.time.Instant;
import java.util.List;
import org.springframework.security.core.Authentication;

/** The self-service inbox is scoped to a login, while all directory operations require a family tenant. */
public interface FamilyService {
    record Result(String tenantId) {}
    record Command(long version, String action, String value) {}
    record Invitation(String id, String familyName, String inviter, Instant expiresAt) {}
    record Inbox(List<CustomerTenant> families, List<Invitation> invitations) {}
    record Person(String id, String name, FamilyRole role, boolean active) {}
    record Pending(String id, String account, Instant expiresAt) {}
    record Snapshot(String name, long version, Instant createdAt, String selfId, String transferTo,
                           List<Person> members, List<Pending> invitations) {}

    Inbox inbox(String actor);
    Result create(String actor, String name, String key);
    Result respond(String actor, String invitation, boolean accept);
    Snapshot read(String tenant, Authentication actor);
    Result change(String tenant, Authentication actor, String operation, Command command, String key);
}
