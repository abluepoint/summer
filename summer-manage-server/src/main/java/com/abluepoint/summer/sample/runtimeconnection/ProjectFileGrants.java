package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.sample.persistence.TenantDirectory;

import com.abluepoint.summer.sample.storage.FileIoError;
import com.abluepoint.summer.sample.enterprise.CustomerTenant;
import org.springframework.security.core.Authentication;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.development.ProjectFiles.ProjectRef;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.sample.storage.FileStorageService;
import jakarta.persistence.*;
import java.io.IOException;
import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class ProjectFileGrants {
    private final EntityManager entities;
    private final JpaQueries db;
    private final FileStorageService files;

    public ProjectFileGrants(EntityManager entities, JpaQueries db, FileStorageService files) {
        this.entities = entities;
        this.db = db;
        this.files = files;
    }

    public enum Access { READ, WRITE }

    public record Member(String username, Access access) {}
    public record Binding(String tenantId, String runtimeId, String projectId, long version, List<Member> members) {}
    public record Choice(String id, String name) {}
    public record CustomerChoice(String id, String name, CustomerTenant.Type customerType) {}
    public record Options(List<CustomerChoice> enterprises, List<Choice> runtimes, List<String> members) {}

    record Route(String repositoryId, Map<String, Access> members) {
        void require(String username, boolean write) {
            Access access = members.get(username);
            if (access == null || write && access != Access.WRITE) {
                throw new AccessDeniedException("项目文件权限不足");
            }
        }
    }

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    Route route(ProjectRef project) {
        var grant = entities.find(ProjectFileGrant.class,
                new ProjectFileGrant.Key(project.runtimeId().toString(), project.projectId().toString()));
        if (grant == null) return null;
        if (!project.tenantId().equals(grant.tenantId)) throw new AccessDeniedException("项目文件权限不足");
        return new Route(grant.repositoryId, Map.copyOf(grant.members));
    }

    // Platform repository management retains its enterprise scope. Personal grants belong to the owner.
    private static final String CUSTOMER_SCOPE = """
            (e.personal_account_id is null or exists (
                select 1 from summer_auth_user u join summer_tenant_member m on m.subject=u.username
                where u.id=e.personal_account_id and u.username=? and u.active=true
                  and m.tenant_id=e.tenant_id and m.status='ACTIVE' and e.status='ACTIVE'))
            """;

    private static String subject(Authentication actor) {
        return actor == null ? null : actor.getName();
    }

    private void requireCustomer(String id, Authentication actor) {
        if (db.queryForObject("select count(*) from " + TenantDirectory.SOURCE + " e where e.tenant_id=? and " + CUSTOMER_SCOPE,
                Integer.class, id, subject(actor)) != 1)
            throw new AccessDeniedException("无权管理此客户的项目文件授权");
    }

    public List<Binding> list(String repositoryId, Authentication actor) {
        var visible = Set.copyOf(db.queryForList("""
                select distinct g.tenant_id from summer_project_file_grant g
                join %s e on e.tenant_id=g.tenant_id where g.repository_id=? and
                """.formatted(TenantDirectory.SOURCE) + CUSTOMER_SCOPE, String.class, repositoryId, subject(actor)));
        if (visible.isEmpty()) return List.of();
        return entities.createQuery("""
                from ProjectFileGrant g where g.repositoryId = :repository and g.tenantId in :visible
                order by g.tenantId, g.key.runtimeId, g.key.projectId
                """, ProjectFileGrant.class).setParameter("repository", repositoryId)
                .setParameter("visible", visible).getResultList().stream()
                .map(ProjectFileGrants::view).toList();
    }

    public Options options(String tenantId, Authentication actor) {
        if (tenantId == null) {
            var customers = db.query("""
                    select e.tenant_id, e.name, e.personal_account_id
                    from %s e where e.status='ACTIVE' and
                    """.formatted(TenantDirectory.SOURCE) + CUSTOMER_SCOPE + " order by e.name,e.tenant_id",
                    (row, index) -> new CustomerChoice(row.getString(1), row.getString(2),
                            row.getObject(3, Long.class) == null ? CustomerTenant.Type.ENTERPRISE : CustomerTenant.Type.PERSONAL),
                    subject(actor));
            return new Options(customers, List.of(), List.of());
        }
        requireCustomer(tenantId, actor);
        var runtimes = entities.createQuery("""
                from RuntimeConnection r where r.tenantId = :enterprise order by r.name, r.id
                """, RuntimeConnection.class).setParameter("enterprise", tenantId).getResultList().stream()
                .filter(runtime -> tenantId.equals(runtime.tenantId))
                .map(runtime -> new Choice(runtime.id, runtime.name)).toList();
        return new Options(List.of(), runtimes, activeMembers(tenantId));
    }

    @Transactional
    public Binding save(String repositoryId, String tenantId, String runtimeId, String projectId,
                        long expectedVersion, List<Member> members, Authentication actor) {
        requireCustomer(tenantId, actor);
        // The runtime row serializes first creation as well as updates across Summer instances.
        var runtime = entities.find(RuntimeConnection.class, runtimeId, LockModeType.PESSIMISTIC_WRITE);
        if (runtime == null || !runtimeId.equals(runtime.id) || !tenantId.equals(runtime.tenantId)) {
            throw SummerException.withMessage(CommonReturnCode.NOT_FOUND, "找不到该客户的运行时");
        }
        var key = new ProjectFileGrant.Key(runtimeId, projectId);
        var grant = entities.find(ProjectFileGrant.class, key);
        if (grant != null && !repositoryId.equals(grant.repositoryId)) {
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "项目已绑定其他存储库");
        }
        if (expectedVersion != (grant == null ? 0 : grant.version)) {
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "授权已变更，请重新打开后再保存");
        }
        var allowed = Set.copyOf(activeMembers(tenantId));
        Map<String, Access> permissions = new LinkedHashMap<>();
        for (Member member : members) {
            if (!allowed.contains(member.username()) || permissions.putIfAbsent(member.username(), member.access()) != null) {
                throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "请选择不重复的有效租户成员");
            }
        }
        requireSharedRepository(repositoryId);
        if (grant == null) {
            grant = new ProjectFileGrant(key, tenantId, repositoryId);
            entities.persist(grant);
        }
        grant.members.clear();
        grant.members.putAll(permissions);
        grant.version++;
        return view(grant);
    }

    private void requireSharedRepository(String id) {
        try {
            files.sharedRepository(id);
        } catch (IOException failure) {
            if (!(FileIoError.reason(failure) instanceof FileStorageService.ReturnCode code)) {
                throw SummerException.withMessage(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE, "无法检查存储库");
            }
            throw switch (code) {
                case NOT_FOUND -> SummerException.withMessage(CommonReturnCode.NOT_FOUND, "找不到存储库");
                case REFUSED, INVALID_REQUEST -> SummerException.withMessage(
                        CommonReturnCode.INVALID_ARGUMENT, "请选择支持多实例共享的文件存储库");
                default -> SummerException.withMessage(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE, "无法检查存储库");
            };
        }
    }

    private List<String> activeMembers(String tenantId) {
        return db.query("""
                select distinct u.username, e.tenant_id from summer_tenant_member m
                join %s e on e.tenant_id = m.tenant_id
                join summer_auth_user u on u.username = m.subject
                where e.tenant_id = ? and e.status = 'ACTIVE' and m.status = 'ACTIVE' and u.active = true
                  and (e.personal_account_id is null or e.personal_account_id=u.id)
                order by u.username
                """.formatted(TenantDirectory.SOURCE), (row, index) -> new Choice(row.getString(1), row.getString(2)), tenantId).stream()
                .filter(row -> tenantId.equals(row.name())).map(Choice::id).toList();
    }

    private static Binding view(ProjectFileGrant grant) {
        var members = grant.members.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(entry -> new Member(entry.getKey(), entry.getValue())).toList();
        return new Binding(grant.tenantId, grant.key.runtimeId(), grant.key.projectId(), grant.version, members);
    }
}

@Entity
@Table(name = "summer_project_file_grant")
class ProjectFileGrant {
    @Embeddable
    record Key(@Column(length = 36) String runtimeId, @Column(length = 36) String projectId) implements Serializable {}

    @EmbeddedId Key key;
    @Column(name = "tenant_id", nullable = false, length = 64, updatable = false) String tenantId;
    @Column(nullable = false, length = 36, columnDefinition = "char(36)", updatable = false) String repositoryId;
    @Column(nullable = false) long version;

    @ElementCollection
    @CollectionTable(name = "summer_project_file_member",
            joinColumns = {@JoinColumn(name = "runtime_id"), @JoinColumn(name = "project_id")})
    @MapKeyColumn(name = "username", length = 128)
    @Column(name = "access_level", nullable = false, length = 8)
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    Map<String, ProjectFileGrants.Access> members = new LinkedHashMap<>();

    protected ProjectFileGrant() {}

    ProjectFileGrant(Key key, String tenantId, String repositoryId) {
        this.key = key;
        this.tenantId = tenantId;
        this.repositoryId = repositoryId;
    }
}
