package com.abluepoint.summer.sample.member;

import com.abluepoint.summer.sample.persistence.JpaQueries;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Callers lock the domain and check the customer-specific admission rules before enrollment. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
class TenantRoster {
  private final JpaQueries db;
  private final MemberDirectory members;
  private final EnterpriseMemberRepository records;

  TenantRoster(JpaQueries db, MemberDirectory members, EnterpriseMemberRepository records) {
    this.db = db;
    this.members = members;
    this.records = records;
  }

  public record Change(String memberId, String before) {}

  public Change enroll(Domain d, String username, String name, java.util.function.Supplier<? extends RuntimeException> conflict) {
    var prior = records.findByTenantIdAndSubject(d.id(), username);
    String display = name == null || name.isBlank() ? username : name.strip();
    String memberId;
    if (prior.isPresent()) {
      var row = prior.get();
      if (!"RESIGNED".equals(row.status)) throw conflict.get();
      memberId = row.memberId;
      clearAssignments(d, row);
      row.displayName = display;
    } else {
      var row =
          records.saveAndFlush(
              new EnterpriseMemberEntity(
                  d.id(), "member-" + UUID.randomUUID(), username, display, "", "ACTIVE"));
      memberId = row.memberId;
    }
    members.changeStatus(d.id(), memberId, "ACTIVE");
    return new Change(memberId, prior.isPresent() ? "RESIGNED" : null);
  }

  public Change remove(Domain d, String username, java.util.function.Supplier<? extends RuntimeException> conflict) {
    var row =
        records
            .findByTenantIdAndSubject(d.id(), username)
            .filter(m -> !"RESIGNED".equals(m.status))
            .orElseThrow(conflict);
    clearAssignments(d, row);
    String before = row.status;
    members.changeStatus(d.id(), row.memberId, "RESIGNED");
    return new Change(row.memberId, before);
  }

  private void clearAssignments(Domain d, EnterpriseMemberEntity row) {
    db.update(
        """
        update summer_agent_runtime_connection set access_version=access_version+1
        where tenant_id=? and runtime_id in
          (select runtime_id from summer_agent_runtime_member where tenant_id=? and member_id=?)
        """, d.id(), d.id(), row.memberId);
    db.update(
        "delete from summer_agent_runtime_member where tenant_id=? and member_id=?",
        d.id(),
        row.memberId);
    db.update(
        "delete from summer_enterprise_group_member where tenant_id=? and member_id=?",
        d.id(),
        row.memberId);
    db.update(
        "delete from summer_organization_membership where tenant_id=? and member_id=?",
        d.id(),
        row.memberId);
    db.update(
        "update summer_organization_unit set leader_member_id=null,version=version+1 where"
            + " tenant_id=? and leader_member_id=?",
        d.id(),
        row.memberId);
    db.update(
        "delete from summer_organization_context where tenant_id=? and subject=?",
        d.id(),
        row.subject);
    db.update(
        "delete from summer_permission_user_role where domain_key=? and username=?",
        d.key(),
        row.subject);
    db.update(
        "update summer_permission_user set version=version+1 where domain_key=? and username=?",
        d.key(),
        row.subject);
  }
}
