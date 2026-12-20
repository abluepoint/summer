package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.sample.persistence.TenantDirectory;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class RuntimeAccess {
    private final EntityManager entities;
    private final JpaQueries db;
    private final BusinessResourceAccess access;

    RuntimeAccess(EntityManager entities, JpaQueries db, BusinessResourceAccess access) {
        this.entities = entities;
        this.db = db;
        this.access = access;
    }

    record Ref(String id) {}
    record Input(long version, List<Ref> members, List<Ref> groups) {}
    record Choice(String id, String name, boolean selected, boolean active) {}
    record Selection(long version, List<Choice> members, List<Choice> groups) {}

    Selection get(String tenant, String id, Authentication actor) {
        requireManager(tenant, actor);
        return selection(runtime(tenant, id, LockModeType.NONE));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Selection save(String tenant, String id, Input input, Authentication actor) {
        requireManager(tenant, actor);
        // Serialize with roster and group changes before taking the runtime lock.
        db.queryForList("select revision from summer_authorization_domain where domain_key=? for update",
                Long.class, Domain.tenant(tenant).key());
        var runtime = runtime(tenant, id, LockModeType.PESSIMISTIC_WRITE);
        if (input.version() != runtime.accessVersion)
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "运行时授权已变更，请重新打开后再保存");
        var current = selection(runtime);
        var members = validate(input.members(), current.members());
        var groups = validate(input.groups(), current.groups());
        runtime.members.clear();
        for (String member : members) runtime.members.add(new RuntimeConnection.Member(tenant, member));
        runtime.groups.clear();
        for (String group : groups) runtime.groups.add(new RuntimeConnection.Group(tenant, group));
        runtime.accessVersion++;
        entities.flush();
        return selection(runtime);
    }

    private static Set<String> validate(List<Ref> input, List<Choice> options) {
        var ids = new HashSet<String>();
        for (var ref : input) ids.add(ref.id());
        if (ids.size() != input.size() || options.stream().filter(o -> ids.contains(o.id())).count() != ids.size())
            throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "请选择本企业有效且不重复的用户和用户组");
        return ids;
    }

    private void requireManager(String tenant, Authentication actor) {
        if (!access.requirePreservingDenial(Domain.tenant(tenant), actor, "运行时管理权限不足", "enterprise.agent-runtimes.write"))
            throw new AccessDeniedException("运行时管理权限不足");
    }

    private RuntimeConnection runtime(String tenant, String id, LockModeType lock) {
        var runtime = entities.find(RuntimeConnection.class, id, lock);
        if (runtime == null || !tenant.equals(runtime.tenantId) || !id.equals(runtime.id))
            throw SummerException.withMessage(CommonReturnCode.NOT_FOUND, "找不到运行时连接");
        return runtime;
    }

    private Selection selection(RuntimeConnection runtime) {
        String tenant = runtime.tenantId;
        var members = db.query("""
                select m.member_id, m.display_name, m.subject, (m.status='ACTIVE' and u.active=true)
                from summer_tenant_member m join summer_auth_user u on u.username=m.subject
                where m.tenant_id=? and m.status<>'RESIGNED' order by m.display_name,m.subject
                """, (row, i) -> {
            String id = row.getString(1), name = row.getString(2), username = row.getString(3);
            String label = name.isBlank() || username.equals(name) ? username : name + " (" + username + ")";
            return new Choice(id, label, runtime.members.contains(new RuntimeConnection.Member(tenant, id)), row.getBoolean(4));
        }, tenant).stream().filter(o -> o.active() || o.selected()).toList();
        var groups = db.query("""
                select id,name from summer_enterprise_user_group where tenant_id=? order by name,id
                """, (row, i) -> new Choice(row.getString(1), row.getString(2),
                runtime.groups.contains(new RuntimeConnection.Group(tenant, row.getString(1))), true), tenant);
        return new Selection(runtime.accessVersion, members, groups);
    }

    private static final String AUTHORIZED = """
                from summer_agent_runtime_connection r
                join %s e on e.tenant_id=r.tenant_id and e.status='ACTIVE'
                join summer_tenant_member m on m.tenant_id=r.tenant_id and m.status='ACTIVE'
                join summer_auth_user u on u.username=m.subject and u.active=true
                where r.tenant_id=? and m.subject=? and r.enabled=true and r.maintenance=false and (
                    exists (select 1 from summer_agent_runtime_member a where a.runtime_id=r.runtime_id
                            and a.tenant_id=m.tenant_id and a.member_id=m.member_id)
                    or exists (select 1 from summer_agent_runtime_group g join summer_enterprise_group_member gm
                               on gm.tenant_id=g.tenant_id and gm.group_id=g.group_id
                               where g.runtime_id=r.runtime_id and g.tenant_id=m.tenant_id and gm.member_id=m.member_id))
                """.formatted(TenantDirectory.SOURCE);

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    RuntimeConnectionService.FileRuntime fileRuntime(String tenant, String subject, UUID runtime) {
        var rows = db.query("select r.runtime_id, r.tenant_id, m.subject, r.token_hash " + AUTHORIZED
                        + " and r.runtime_id=? and (e.personal_account_id is null or e.personal_account_id=u.id)",
                (row, i) -> {
                    if (!tenant.equals(row.getString(2)) || !subject.equals(row.getString(3))
                            || !runtime.toString().equals(row.getString(1)))
                        throw new AccessDeniedException("项目文件权限不足");
                    return new RuntimeConnectionService.FileRuntime(row.getString(1), tenant, row.getString(4));
                }, tenant, subject, runtime.toString());
        if (rows.size() != 1) throw new AccessDeniedException("未获该运行时的使用授权");
        return rows.getFirst();
    }

    // Read current membership on each use, including requests on an already open socket.
    public Set<UUID> authorized(String tenant, String subject) {
        var allowed = new HashSet<UUID>();
        db.query("select r.runtime_id, r.tenant_id, m.subject " + AUTHORIZED, row -> {
            if (tenant.equals(row.getString(2)) && subject.equals(row.getString(3)))
                allowed.add(UUID.fromString(row.getString(1)));
        }, tenant, subject);
        return Set.copyOf(allowed);
    }
}
