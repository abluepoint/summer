package com.abluepoint.summer.sample.member;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.sample.authorization.AuthorizationChangeEventService;
import com.abluepoint.summer.sample.authorization.application.permission.ManagedPermissionAccess;
import com.abluepoint.summer.sample.enterprise.CustomerTenant;
import com.abluepoint.summer.sample.enterprise.CustomerTenantDirectory;
import com.abluepoint.summer.sample.enterprise.DirectoryJournal;
import com.abluepoint.summer.sample.family.FamilyRole;
import com.abluepoint.summer.sample.family.FamilyService;
import com.abluepoint.summer.sample.family.PlatformFamilies;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static com.abluepoint.summer.sample.family.FamilyRole.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class FamilyDirectory implements FamilyService, PlatformFamilies {
    private final JpaQueries db;
    private final MemberDirectory members;
    private final TenantRoster roster;
    private final DirectoryJournal journal;
    private final CustomerTenantDirectory tenants;
    private final ManagedPermissionAccess access;
    private final AuthorizationChangeEventService events;
    private final ApplicationEventPublisher publisher;
    private final RequestIdAccessor requests;

    FamilyDirectory(JpaQueries db, MemberDirectory members, TenantRoster roster, DirectoryJournal journal,
                  CustomerTenantDirectory tenants, ManagedPermissionAccess access, AuthorizationChangeEventService events,
                  ApplicationEventPublisher publisher, RequestIdAccessor requests) {
        this.db = db;
        this.members = members;
        this.roster = roster;
        this.journal = journal;
        this.tenants = tenants;
        this.access = access;
        this.events = events;
        this.publisher = publisher;
        this.requests = requests;
    }

    private record Family(String id, String name, long version, Instant createdAt, String transferTo) {}
    private record Member(String subject, Person person) {}
    private static final String DIRECTORY = """
            from summer_family f join summer_customer c on c.family_id=f.family_id and c.customer_type='FAMILY'
            join summer_tenant t on t.customer_id=c.customer_id
            """;
    private static final String FAMILY = DIRECTORY + " and t.status='ACTIVE' ";

    @Transactional(readOnly = true)
    @Override
    public Inbox inbox(String actor) {
        var available = tenants.visibleTo(actor).stream().filter(c -> c.customerType() == CustomerTenant.Type.FAMILY).toList();
        var invitations = db.query("""
                select i.invitation_id,f.name,m.display_name,i.expires_at
                """ + FAMILY + """
                join summer_family_invitation i on i.tenant_id=t.tenant_id
                join summer_auth_user u on u.id=i.account_id and u.active=true
                join summer_tenant_member m on m.tenant_id=t.tenant_id and m.member_id=i.inviter_id and m.status='ACTIVE'
                where u.username=? and f.status='ACTIVE' and i.status='PENDING' and i.expires_at>CURRENT_TIMESTAMP
                order by i.created_at desc
                """, (r,n) -> new Invitation(r.getString(1),r.getString(2),r.getString(3),r.getInstant(4)), actor);
        return new Inbox(available, invitations);
    }

    @Override
    public Result create(String actor, String name, String key) {
        return create(actor, actor, name, key, null);
    }

    @Override
    public Result create(Authentication actor, Create input, String key) {
        return create(actor.getName(), input.owner().strip(), input.name(), key, actor);
    }

    private Result create(String actor, String owner, String name, String key, Authentication administrator) {
        boolean platform = administrator != null;
        lockCatalog();
        if (platform) access.requireManagement(Domain.platform(), administrator, true);
        String personal = db.queryForList("""
                select t.tenant_id from summer_auth_user u join summer_customer c on c.personal_account_id=u.id
                join summer_tenant t on t.customer_id=c.customer_id
                where u.active=true and u.username=? and t.status='ACTIVE' for update
                """, String.class, owner).stream().findFirst().orElseThrow(() -> conflict("请选择启用的所有人账号"));
        String fingerprint = DigestUtils.sha256Hex(name.strip());
        String operation = operation(platform ? "platform:" + actor : actor, key);
        var prior = replay(personal, operation, fingerprint);
        if (prior != null) return prior;
        String id = UUID.randomUUID().toString();
        db.update("""
                insert into summer_family(family_id,name,status,version,created_at)
                values (?,?,'ACTIVE',1,CURRENT_TIMESTAMP(6))
                """, id, name.strip());
        String tenant = tenants.registerFamily(id);
        publisher.publishEvent(new CustomerTenant.FamilyCreated(tenant, owner, requests.currentRequestId()));
        enroll(tenant, owner, OWNER);
        audit(tenant, actor, platform ? "PLATFORM_CREATE" : "CREATE", id, 1);
        return remember(personal, operation, fingerprint, tenant);
    }

    private void lockCatalog() {
        if (db.queryForList("""
                select revision from summer_authorization_domain
                where domain_key='PLATFORM:platform' and engine_mode='MANAGED' for update
                """, Long.class).isEmpty()) throw denied();
    }

    private Family family(String tenant, boolean write) {
        return family(tenant, write, null);
    }

    private Family family(String tenant, boolean write, Authentication administrator) {
        if (write) {
            lockCatalog();
            members.lockForAuthorization(tenant);
        }
        if (administrator != null) access.requireManagement(Domain.platform(), administrator, write);
        return db.query("""
                select f.family_id,f.name,f.version,f.created_at,
                       case when f.transfer_until>CURRENT_TIMESTAMP then f.transfer_to end as transfer_target
                """ + (administrator == null ? FAMILY : DIRECTORY) + " where t.tenant_id=? and f.status='ACTIVE'" + (write ? " for update" : ""),
                (r,n) -> new Family(r.getString(1),r.getString(2),r.getLong(3),r.getInstant(4),r.getString(5)),
                tenant).stream().findFirst().orElseThrow(FamilyDirectory::denied);
    }

    private List<Member> people(String tenant) {
        return db.query("""
                select m.subject,m.member_id,m.display_name,r.code,u.active
                from summer_tenant_member m join summer_auth_user u on u.username=m.subject
                join summer_permission_user_role g on g.domain_key=concat('TENANT:',m.tenant_id) and g.username=m.subject
                join summer_authorization_role r on r.role_id=g.role_id and r.tenant_id=m.tenant_id
                where m.tenant_id=? and m.status='ACTIVE' and r.built_in=true and r.status='ACTIVE'
                order by m.created_at,m.member_id
                """, (r,n) -> new Member(r.getString(1), new Person(r.getString(2), r.getString(3),
                        role(r.getString(4)), r.getBoolean(5))), tenant);
    }

    private static FamilyRole role(String code) {
        for (var r : FamilyRole.values()) if (r.code().equals(code)) return r;
        throw denied();
    }

    private static Member self(List<Member> people, String name) {
        return people.stream().filter(m -> m.subject.equals(name) && m.person.active()).findFirst()
                .orElseThrow(FamilyDirectory::denied);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    @Override
    public Snapshot read(String tenant, Authentication actor) {
        access.requireManagement(Domain.tenant(tenant), actor, false);
        var family = family(tenant, false);
        var people = people(tenant);
        var me = self(people, actor.getName()).person;
        List<Pending> pending = me.role() == MEMBER ? List.of() : db.query("""
                select i.invitation_id,u.username,i.expires_at from summer_family_invitation i
                join summer_auth_user u on u.id=i.account_id
                where i.tenant_id=? and i.status='PENDING' and i.expires_at>CURRENT_TIMESTAMP order by i.created_at
                """, (r,n) -> new Pending(r.getString(1),r.getString(2),r.getInstant(3)), tenant);
        return new Snapshot(family.name, family.version, family.createdAt, me.id(), family.transferTo,
                people.stream().map(Member::person).toList(), pending);
    }

    @Override
    public Result respond(String actor, String invitation, boolean accept) {
        String tenant = db.queryForList("""
                select i.tenant_id from summer_family_invitation i join summer_auth_user u on u.id=i.account_id
                where i.invitation_id=? and u.username=? and u.active=true
                """, String.class, invitation, actor).stream().findFirst().orElseThrow(FamilyDirectory::denied);
        var family = family(tenant, true);
        String status = accept ? "ACCEPTED" : "DECLINED";
        var row = db.queryForList("""
                select i.status,i.inviter_id from summer_family_invitation i join summer_auth_user u on u.id=i.account_id
                where i.tenant_id=? and i.invitation_id=? and u.username=? and u.active=true for update
                """, tenant, invitation, actor).stream().findFirst().orElseThrow(FamilyDirectory::denied);
        if (status.equals(row.get("status"))) return new Result(accept ? tenant : null);
        if (accept && people(tenant).stream().noneMatch(m -> m.person.id().equals(row.get("inviter_id"))
                && m.person.active() && m.person.role() != MEMBER)) throw conflict("邀请人已无邀请权限");
        finishInvitation(tenant, invitation, status);
        if (accept) enroll(tenant, actor, MEMBER);
        changed(tenant, family, actor, status, invitation);
        return new Result(accept ? tenant : null);
    }

    private void finishInvitation(String tenant, String id, String status) {
        if (db.update("""
                update summer_family_invitation set status=? where tenant_id=? and invitation_id=?
                and status='PENDING' and expires_at>CURRENT_TIMESTAMP
                """, status, tenant, id) != 1) throw conflict("邀请已失效，请刷新后重试");
    }

    private void invite(String tenant, String inviter, String username) {
        var ids = db.queryForList("""
                select u.id from summer_auth_user u where u.username=? and u.active=true
                and not exists (select 1 from summer_tenant_member m where m.tenant_id=? and m.subject=u.username
                    and m.status<>'RESIGNED')
                and not exists (select 1 from summer_family_invitation i where i.tenant_id=? and i.account_id=u.id
                    and i.status='PENDING' and i.expires_at>CURRENT_TIMESTAMP)
                """, Long.class, username, tenant, tenant);
        if (ids.size() != 1) throw conflict("账号不可邀请、已加入或已有待处理邀请");
        db.update("""
                insert into summer_family_invitation(invitation_id,tenant_id,inviter_id,account_id,status,expires_at,created_at)
                values (?,?,?,?,'PENDING',?,CURRENT_TIMESTAMP(6))
                """, UUID.randomUUID().toString(), tenant, inviter, ids.getFirst(), deadline());
    }

    private static Timestamp deadline() {
        return Timestamp.from(Instant.now().plus(7, ChronoUnit.DAYS));
    }

    @Override
    public Result change(String tenant, Authentication actor, String operation, Command command, String key) {
        var family = family(tenant, true);
        access.requireManagement(Domain.tenant(tenant), actor, true);
        String username = actor.getName();
        String receipt = operation(username, key);
        String fingerprint = DigestUtils.sha256Hex(operation + ":" + command);
        var prior = replay(tenant, receipt, fingerprint);
        if (prior != null) return prior;
        checkVersion(family, command.version());
        var people = people(tenant);
        var me = self(people, username);
        String value = command.value() == null ? "" : command.value().strip();
        boolean own = me.person.role() == OWNER;
        String expected = switch (command.action()) {
            case "NICKNAME", "LEAVE", "ACCEPT_TRANSFER", "DECLINE_TRANSFER" -> "self";
            case "RENAME", "INVITE", "REVOKE", "REMOVE" -> "manage";
            case "TRANSFER", "CANCEL_TRANSFER", "PROMOTE", "DEMOTE", "DISSOLVE" -> "owner";
            default -> throw denied();
        };
        if (!expected.equals(operation) || !me.person.role().permissions().contains(operation)) throw denied();
        boolean needsValue = switch (command.action()) {
            case "LEAVE", "ACCEPT_TRANSFER", "DECLINE_TRANSFER", "CANCEL_TRANSFER", "DISSOLVE" -> false;
            default -> true;
        };
        if (needsValue == value.isEmpty()) throw invalid();
        String target = me.person.id();
        switch (command.action()) {
            case "NICKNAME" -> db.update("""
                    update summer_tenant_member set display_name=?,version=version+1,updated_at=CURRENT_TIMESTAMP(6)
                    where tenant_id=? and member_id=?
                    """, value, tenant, me.person.id());
            case "RENAME" -> {
                if (value.length() > 80) throw invalid();
                db.update("update summer_family set name=? where family_id=?", value, family.id);
            }
            case "INVITE" -> invite(tenant, me.person.id(), value);
            case "REVOKE" -> {
                finishInvitation(tenant, value, "REVOKED");
                target = value;
            }
            case "REMOVE", "PROMOTE", "DEMOTE", "TRANSFER" -> {
                Member other = people.stream().filter(m -> m.person.id().equals(value)).findFirst()
                        .orElseThrow(FamilyDirectory::denied);
                if (other.equals(me) || other.person.role() == OWNER) throw denied();
                target = other.person.id();
                switch (command.action()) {
                    case "REMOVE" -> {
                        if (!own && other.person.role() != MEMBER) throw denied();
                        remove(tenant, family, other);
                    }
                    case "PROMOTE" -> {
                        if (!other.person.active() || other.person.role() != MEMBER) throw denied();
                        assign(tenant, other.subject, ADMIN);
                    }
                    case "DEMOTE" -> {
                        if (other.person.role() != ADMIN) throw denied();
                        revokeInvitations(tenant, other.person.id());
                        assign(tenant, other.subject, MEMBER);
                    }
                    case "TRANSFER" -> {
                        if (!other.person.active() || family.transferTo != null) throw conflict("无法发起移交，请刷新后重试");
                        db.update("update summer_family set transfer_to=?,transfer_until=? where family_id=?",
                                target, deadline(), family.id);
                    }
                }
            }
            case "ACCEPT_TRANSFER", "DECLINE_TRANSFER" -> {
                if (!me.person.id().equals(family.transferTo)) throw denied();
                if (command.action().equals("ACCEPT_TRANSFER")) {
                    Member owner = people.stream().filter(m -> m.person.role() == OWNER && m.person.active())
                            .findFirst().orElseThrow(FamilyDirectory::denied);
                    transfer(tenant, owner, me);
                }
                clearTransfer(family);
            }
            case "CANCEL_TRANSFER" -> clearTransfer(family);
            case "LEAVE" -> {
                if (own) throw conflict("请先移交或解散家庭");
                remove(tenant, family, me);
            }
            case "DISSOLVE" -> {
                for (var person : people) remove(tenant, family, person);
                clearTransfer(family);
                db.update("update summer_family set status='DISSOLVED' where family_id=?", family.id);
                db.update("update summer_tenant set status='DISABLED' where tenant_id=?", tenant);
            }
            default -> throw denied();
        }
        changed(tenant, family, username, command.action(), target);
        return remember(tenant, receipt, fingerprint, tenant);
    }

    private void transfer(String tenant, Member owner, Member recipient) {
        revokeInvitations(tenant, owner.person.id());
        assign(tenant, owner.subject, MEMBER);
        assign(tenant, recipient.subject, OWNER);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Row> list(Authentication actor) {
        access.requireManagement(Domain.platform(), actor, false);
        return db.query("""
                select t.tenant_id,f.name,t.status,m.subject,m.display_name,u.active,
                    (select count(*) from summer_tenant_member other where other.tenant_id=t.tenant_id
                       and other.status='ACTIVE') as member_count,f.version,f.created_at
                """ + DIRECTORY + """
                join summer_tenant_member m on m.tenant_id=t.tenant_id and m.status='ACTIVE'
                join summer_auth_user u on u.username=m.subject
                join summer_permission_user_role g on g.domain_key=concat('TENANT:',t.tenant_id) and g.username=m.subject
                join summer_authorization_role r on r.role_id=g.role_id and r.tenant_id=t.tenant_id
                where f.status='ACTIVE' and r.built_in=true and r.code=?
                order by f.created_at desc,t.tenant_id
                """, (r,n) -> new Row(r.getString(1), r.getString(2), r.getString(3), r.getString(4),
                        r.getString(5), r.getBoolean(6), r.getInt(7), r.getLong(8), r.getInstant(9)), OWNER.code());
    }

    @Override
    @Transactional(readOnly = true)
    public List<Account> candidates(Authentication actor, String query) {
        access.requireManagement(Domain.platform(), actor, false);
        if (query.isBlank()) return List.of();
        return db.query("""
                select u.username,coalesce(nullif(trim(u.profile_nickname),''),u.username) as nickname
                from summer_auth_user u join summer_customer c on c.personal_account_id=u.id
                join summer_tenant t on t.customer_id=c.customer_id
                where u.active=true and t.status='ACTIVE'
                  and (locate(lower(?),lower(u.username))>0 or locate(lower(?),lower(u.profile_nickname))>0)
                order by u.username limit 50
                """, (r,n) -> new Account(r.getString(1), r.getString(2)), query.strip(), query.strip());
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<MemberView> members(Authentication actor, String tenant) {
        family(tenant, false, actor);
        return people(tenant).stream().map(m -> new MemberView(m.subject, m.person)).toList();
    }

    @Override
    public Result update(Authentication actor, String tenant, Edit input) {
        var current = family(tenant, true, actor);
        checkVersion(current, input.version());
        db.update("update summer_family set name=? where family_id=?", input.name().strip(), current.id);
        db.update("update summer_tenant set status=? where tenant_id=?", input.status(), tenant);
        changed(tenant, current, actor.getName(), "PLATFORM_" + input.status(), current.id);
        return new Result(tenant);
    }

    @Override
    public Result owner(Authentication actor, String tenant, Owner input) {
        var current = family(tenant, true, actor);
        checkVersion(current, input.version());
        var people = people(tenant);
        var owner = people.stream().filter(m -> m.person.role() == OWNER).findFirst().orElseThrow(FamilyDirectory::denied);
        var recipient = people.stream().filter(m -> m.person.id().equals(input.memberId())
                && m.person.active() && m.person.role() != OWNER).findFirst()
                .orElseThrow(() -> conflict("请选择本家庭内已启用的其他成员"));
        transfer(tenant, owner, recipient);
        clearTransfer(current);
        changed(tenant, current, actor.getName(), "PLATFORM_TRANSFER", recipient.person.id());
        return new Result(tenant);
    }

    private static void checkVersion(Family current, long version) {
        if (current.version != version) throw conflict("家庭信息已变更，请刷新后重试");
    }

    private void revokeInvitations(String tenant, String member) {
        db.update("""
                update summer_family_invitation set status='REVOKED'
                where tenant_id=? and inviter_id=? and status='PENDING'
                """, tenant, member);
    }

    private void remove(String tenant, Family family, Member member) {
        revokeInvitations(tenant, member.person.id());
        if (member.person.id().equals(family.transferTo)) clearTransfer(family);
        roster.remove(Domain.tenant(tenant), member.subject, () -> conflict("成员已退出"));
    }

    private void clearTransfer(Family family) {
        db.update("update summer_family set transfer_to=null,transfer_until=null where family_id=?", family.id);
    }

    private void enroll(String tenant, String subject, FamilyRole role) {
        Domain domain = Domain.tenant(tenant);
        String nickname = db.queryForObject("""
                select coalesce(nullif(trim(profile_nickname),''),username) from summer_auth_user
                where username=? and active=true
                """, String.class, subject);
        var change = roster.enroll(domain, subject, nickname, () -> conflict("已经加入该家庭"));
        if (change.before() == null)
            db.update("insert into summer_permission_user values (?,?,1)", domain.key(), subject);
        assign(tenant, subject, role);
    }

    private void assign(String tenant, String subject, FamilyRole role) {
        String key = Domain.tenant(tenant).key();
        db.update("delete from summer_permission_user_role where domain_key=? and username=?", key, subject);
        if (db.update("""
                insert into summer_permission_user_role(domain_key,username,role_id)
                select ?,?,role_id from summer_authorization_role
                where tenant_id=? and code=? and status='ACTIVE' and built_in=true
                """, key, subject, tenant, role.code()) != 1) throw denied();
        db.update("update summer_permission_user set version=version+1 where domain_key=? and username=?", key, subject);
    }

    private void changed(String tenant, Family family, String actor, String action, String target) {
        if (db.update("update summer_family set version=version+1 where family_id=? and version=?",
                family.id, family.version) != 1) throw conflict("家庭信息已变更，请刷新后重试");
        audit(tenant, actor, action, target, family.version + 1);
    }

    private void audit(String tenant, String actor, String action, String target, long version) {
        String requestId = requests.currentRequestId();
        journal.audit(tenant, "family.audit", target, Map.of("actor", actor, "action", action,
                "version", version, "requestId", requestId));
        events.enqueue(Domain.tenant(tenant), "FAMILY", target, action, version, requestId);
    }

    private static String operation(String actor, String key) {
        if (key == null || key.isBlank() || key.length() > 128) throw invalid();
        return DigestUtils.sha256Hex(actor + "\n" + key);
    }

    private Result replay(String tenant, String key, String fingerprint) {
        return journal.find(tenant, "family.change", key).map(r -> {
            if (!fingerprint.equals(r.fingerprint())) throw conflict("请求标识已使用");
            return journal.decode(r, Result.class);
        }).orElse(null);
    }

    private Result remember(String tenant, String key, String fingerprint, String id) {
        var result = new Result(id);
        journal.remember(tenant, "family.change", key, fingerprint, result);
        return result;
    }

    private static AccessDeniedException denied() { return new AccessDeniedException("无权执行此家庭操作"); }
    private static SummerException invalid() { return SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "请检查家庭操作参数"); }
    private static SummerException conflict(String message) { return SummerException.withMessage(CommonReturnCode.CONFLICT, message); }
}
