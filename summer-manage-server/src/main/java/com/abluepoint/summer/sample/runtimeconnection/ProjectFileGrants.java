package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.sample.storage.FileIoError;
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
    public record Binding(String enterpriseId, String runtimeId, String projectId, long version, List<Member> members) {}
    public record Choice(String id, String name) {}
    public record Options(List<Choice> enterprises, List<Choice> runtimes, List<String> members) {}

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
        if (!project.enterpriseId().equals(grant.enterpriseId)) throw new AccessDeniedException("项目文件权限不足");
        return new Route(grant.repositoryId, Map.copyOf(grant.members));
    }

    public List<Binding> list(String repositoryId) {
        return entities.createQuery("""
                from ProjectFileGrant g where g.repositoryId = :repository
                order by g.enterpriseId, g.key.runtimeId, g.key.projectId
                """, ProjectFileGrant.class).setParameter("repository", repositoryId).getResultList().stream()
                .map(ProjectFileGrants::view).toList();
    }

    public Options options(String enterpriseId) {
        if (enterpriseId == null) {
            var enterprises = db.query("""
                    select enterprise_id, name from summer_enterprise where status = 'ACTIVE'
                    order by name, enterprise_id
                    """, (row, index) -> new Choice(row.getString(1), row.getString(2)));
            return new Options(enterprises, List.of(), List.of());
        }
        var runtimes = entities.createQuery("""
                from RuntimeConnection r where r.enterpriseId = :enterprise order by r.name, r.id
                """, RuntimeConnection.class).setParameter("enterprise", enterpriseId).getResultList().stream()
                .filter(runtime -> enterpriseId.equals(runtime.enterpriseId))
                .map(runtime -> new Choice(runtime.id, runtime.name)).toList();
        return new Options(List.of(), runtimes, activeMembers(enterpriseId));
    }

    @Transactional
    public Binding save(String repositoryId, String enterpriseId, String runtimeId, String projectId,
                        long expectedVersion, List<Member> members) {
        // The runtime row serializes first creation as well as updates across Summer instances.
        var runtime = entities.find(RuntimeConnection.class, runtimeId, LockModeType.PESSIMISTIC_WRITE);
        if (runtime == null || !runtimeId.equals(runtime.id) || !enterpriseId.equals(runtime.enterpriseId)) {
            throw SummerException.withMessage(CommonReturnCode.NOT_FOUND, "找不到该企业的运行时");
        }
        var key = new ProjectFileGrant.Key(runtimeId, projectId);
        var grant = entities.find(ProjectFileGrant.class, key);
        if (grant != null && !repositoryId.equals(grant.repositoryId)) {
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "项目已绑定其他存储库");
        }
        if (expectedVersion != (grant == null ? 0 : grant.version)) {
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "授权已变更，请重新打开后再保存");
        }
        var allowed = Set.copyOf(activeMembers(enterpriseId));
        Map<String, Access> permissions = new LinkedHashMap<>();
        for (Member member : members) {
            if (!allowed.contains(member.username()) || permissions.putIfAbsent(member.username(), member.access()) != null) {
                throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "请选择不重复的有效企业成员");
            }
        }
        requireSharedRepository(repositoryId);
        if (grant == null) {
            grant = new ProjectFileGrant(key, enterpriseId, repositoryId);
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

    private List<String> activeMembers(String enterpriseId) {
        return db.query("""
                select distinct u.username, e.enterprise_id from summer_enterprise_member m
                join summer_enterprise e on e.enterprise_id = m.enterprise_id
                join summer_auth_user u on u.username = m.subject
                where e.enterprise_id = ? and e.status = 'ACTIVE' and m.status = 'ACTIVE' and u.active = true
                order by u.username
                """, (row, index) -> new Choice(row.getString(1), row.getString(2)), enterpriseId).stream()
                .filter(row -> enterpriseId.equals(row.name())).map(Choice::id).toList();
    }

    private static Binding view(ProjectFileGrant grant) {
        var members = grant.members.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(entry -> new Member(entry.getKey(), entry.getValue())).toList();
        return new Binding(grant.enterpriseId, grant.key.runtimeId(), grant.key.projectId(), grant.version, members);
    }
}

@Entity
@Table(name = "summer_project_file_grant")
class ProjectFileGrant {
    @Embeddable
    record Key(@Column(length = 36) String runtimeId, @Column(length = 36) String projectId) implements Serializable {}

    @EmbeddedId Key key;
    @Column(nullable = false, length = 64, updatable = false) String enterpriseId;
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

    ProjectFileGrant(Key key, String enterpriseId, String repositoryId) {
        this.key = key;
        this.enterpriseId = enterpriseId;
        this.repositoryId = repositoryId;
    }
}
