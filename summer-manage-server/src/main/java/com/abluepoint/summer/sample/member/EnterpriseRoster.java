package com.abluepoint.summer.sample.member;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.sample.authorization.application.permission.InterfaceOperationService;
import com.abluepoint.summer.sample.authorization.application.permission.PlatformDirectoryService.Person;
import com.abluepoint.summer.sample.authorization.application.permission.PlatformDirectoryService.RosterGroup;
import com.abluepoint.summer.sample.enterprise.EnterpriseRegistry;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.sample.resource.ManagedConsumerAuthorization;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.util.*;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
class EnterpriseRoster {
  private final JpaQueries db;
  private final MemberDirectory members;
  private final EnterpriseMemberRepository records;
  private final EnterpriseRegistry enterprises;
  private final MemberService service;
  private final com.abluepoint.summer.sample.enterprise.DirectoryJournal journal;
  private final InterfaceOperationService operations;
  private final ManagedConsumerAuthorization access;
  private final RequestIdAccessor requests;

  EnterpriseRoster(
      JpaQueries db,
      MemberDirectory members,
      EnterpriseMemberRepository records,
      EnterpriseRegistry enterprises,
      MemberService service,
      com.abluepoint.summer.sample.enterprise.DirectoryJournal journal,
      InterfaceOperationService operations,
      ManagedConsumerAuthorization access,
      RequestIdAccessor requests) {
    this.db = db;
    this.members = members;
    this.records = records;
    this.enterprises = enterprises;
    this.service = service;
    this.journal = journal;
    this.operations = operations;
    this.access = access;
    this.requests = requests;
  }

  private long version(Domain d) {
    return db.queryForObject(
        "select revision from summer_authorization_domain where domain_key=?", Long.class, d.key());
  }

  @Transactional(readOnly = true)
  Map<String, Object> roster(Domain d, Authentication actor) {
    access.require(d, actor, "enterprise.members.read");
    var result = new LinkedHashMap<String, Object>();
    result.put("version", version(d));
    var roster = members.list(d.id()).stream().filter(m -> !"RESIGNED".equals(m.status())).toList();
    result.put(
        "people",
        roster.stream()
            .sorted(
                Comparator.comparing(MemberDirectory.Member::displayName)
                    .thenComparing(MemberDirectory.Member::subject))
            .map(
                m ->
                    Map.of(
                        "username",
                        m.subject(),
                        "displayName",
                        m.displayName(),
                        "active",
                        "ACTIVE".equals(m.status()),
                        "memberId",
                        m.memberId()))
            .toList());
    result.put("memberRevision", service.revision(d.id()));
    var grants =
        operations.qualify(
            d,
            actor,
            List.of("roles.assign", "roster.groups", "roster.groupRead"),
            requests.currentRequestId());
    var groups = new LinkedHashMap<String, RosterGroup>();
    if (grants.get("roster.groups") || grants.get("roster.groupRead")) {
      db.query(
          """
select g.id,g.name,g.description,m.subject from summer_enterprise_user_group g
left join summer_enterprise_group_member gm on gm.group_id=g.id and gm.enterprise_id=g.enterprise_id
left join summer_enterprise_member m on m.enterprise_id=gm.enterprise_id and m.member_id=gm.member_id and m.status<>'RESIGNED'
where g.enterprise_id=? order by g.name,g.id,m.subject
""",
          rs -> {
            var id = rs.getString(1);
            var row = groups.get(id);
            if (row == null) {
              row = new RosterGroup(id, rs.getString(2), rs.getString(3), new ArrayList<>());
              groups.put(id, row);
            }
            if (rs.getString(4) != null) row.administrators().add(rs.getString(4));
          },
          d.id());
    }
    result.put("groups", groups.values());
    if (grants.get("roles.assign")) {
      result.put(
          "roles",
          db.queryForList(
              """
select r.role_id as roleId,r.name,r.status from summer_permission_role dr join summer_authorization_role r
on r.role_id=dr.role_id where dr.domain_key=? order by r.name,r.role_id
""",
              d.key()));
      result.put(
          "assignments",
          db.queryForList(
              """
select u.username,u.version,r.role_id as roleId from summer_permission_user u
join summer_enterprise_member m on m.subject=u.username and m.enterprise_id=? and m.status<>'RESIGNED'
left join summer_permission_user_role r on r.domain_key=u.domain_key and r.username=u.username
where u.domain_key=? order by u.username,r.role_id
""",
              d.id(),
              d.key()));
    }
    return result;
  }

  @Transactional(readOnly = true)
  List<Person> candidates(Domain d, Authentication actor, String term) {
    access.require(d, actor, "enterprise.members.write");
    if (term.isBlank()) return List.of();
    return db.query(
        """
select u.username from summer_auth_user u where u.active=true and locate(lower(?),lower(u.username))>0
and not exists(select 1 from summer_enterprise_member m where m.enterprise_id=? and m.subject=u.username and m.status<>'RESIGNED')
order by u.username limit 50
""",
        (r, i) -> new Person(r.getString(1), r.getString(1), true),
        term.strip(),
        d.id());
  }

  private void write(Domain d, Authentication actor, String condition) {
    members.lockForAuthorization(d.id());
    enterprises.lock(d.id());
    access.require(d, actor, "enterprise.members.write");
    if (!("\"" + version(d) + "\"").equals(condition))
      throw SummerException.withMessage(
          SampleTransportReturnCode.PRECONDITION_FAILED, "企业用户名单已变化，请刷新后重试");
  }

  void add(Domain d, Authentication actor, String condition, String username, String name) {
    write(d, actor, condition);
    if (db.queryForObject(
            "select count(*) from summer_auth_user where username=? and active=true",
            Integer.class,
            username)
        != 1) throw conflict();
    var prior = records.findByEnterpriseIdAndSubject(d.id(), username);
    String display = name == null || name.isBlank() ? username : name.strip();
    String memberId;
    if (prior.isPresent()) {
      var row = prior.get();
      if (!"RESIGNED".equals(row.status)) throw conflict();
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
    audit(
        d,
        actor,
        memberId,
        "MEMBER_ADDED_TO_ROSTER",
        prior.isPresent() ? "RESIGNED" : null,
        "ACTIVE");
  }

  private static SummerException conflict() {
    return SummerException.withMessage(MemberReturnCode.CONFLICT, "请选择尚未加入本企业的启用账号");
  }

  void remove(Domain d, Authentication actor, String condition, String username) {
    write(d, actor, condition);
    var row =
        records
            .findByEnterpriseIdAndSubject(d.id(), username)
            .filter(m -> !"RESIGNED".equals(m.status))
            .orElseThrow(EnterpriseRoster::conflict);
    clearAssignments(d, row);
    String before = row.status;
    members.changeStatus(d.id(), row.memberId, "RESIGNED");
    audit(d, actor, row.memberId, "MEMBER_REMOVED_FROM_ROSTER", before, "RESIGNED");
  }

  private void audit(
      Domain domain,
      Authentication actor,
      String memberId,
      String action,
      String before,
      String after) {
    journal.audit(
        domain.id(),
        "member.audit",
        memberId,
        new MemberService.AuditEvent(
            actor.getName(),
            domain.id(),
            memberId,
            action,
            before,
            after,
            requests.currentRequestId()));
  }

  private void clearAssignments(Domain d, EnterpriseMemberEntity row) {
    db.update(
        """
        update summer_agent_runtime_connection set access_version=access_version+1
        where enterprise_id=? and runtime_id in
          (select runtime_id from summer_agent_runtime_member where enterprise_id=? and member_id=?)
        """, d.id(), d.id(), row.memberId);
    db.update(
        "delete from summer_agent_runtime_member where enterprise_id=? and member_id=?",
        d.id(),
        row.memberId);
    db.update(
        "delete from summer_enterprise_group_member where enterprise_id=? and member_id=?",
        d.id(),
        row.memberId);
    db.update(
        "delete from summer_organization_membership where enterprise_id=? and member_id=?",
        d.id(),
        row.memberId);
    db.update(
        "update summer_organization_unit set leader_member_id=null,version=version+1 where"
            + " enterprise_id=? and leader_member_id=?",
        d.id(),
        row.memberId);
    db.update(
        "delete from summer_organization_context where enterprise_id=? and subject=?",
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
