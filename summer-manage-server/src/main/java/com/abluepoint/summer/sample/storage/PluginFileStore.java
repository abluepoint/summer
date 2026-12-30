package com.abluepoint.summer.sample.storage;

import com.abluepoint.summer.cache.CacheScope;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.apache.commons.codec.digest.DigestUtils;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.core.exception.SdkException;
import java.io.IOException;
import java.util.*;

import static com.abluepoint.summer.sample.storage.PluginStoredFile.State.*;

/** References belong to one caller, installation, record incarnation and declared purpose. */
@Service
public class PluginFileStore {
    public static final int MAX_BYTES = 256 * 1024;
    public record Policy(String pluginId, String category, String repositoryId, String folder,
                         int pendingMinutes, int retentionDays, long revision) {}
    public record Binding(String plugin, String install, String tenant, String subject, String resource,
                          String record, String instance, String category) {
        public Binding {
            for (var key : List.of(plugin,install,tenant,subject,resource,record,instance,category))
                if (key.isBlank()) throw new SummerException(CommonReturnCode.FORBIDDEN);
        }
        String key() { return CacheScope.digest(plugin,install,tenant,subject,resource,record,instance,category); }
        String policy() { return policyKey(plugin,category); }
    }
    public record Reference(String id, String name, int size) {}
    public record Download(Reference reference, byte[] bytes) {}

    private final EntityManager em;
    private final TransactionTemplate tx;
    private final FileStoragePolicies policies;

    public PluginFileStore(EntityManager em, PlatformTransactionManager transactions, FileStoragePolicies policies) {
        this.em = em;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.policies = policies;
    }

    private static String policyKey(String plugin, String category) {
        if (plugin == null || !plugin.matches("[a-z][a-z0-9-]{2,119}") || category == null
                || !category.matches("[a-z][a-z0-9-]{1,63}")) throw invalid();
        return plugin + "/" + category;
    }

    public List<Policy> policies() {
        return tx.execute(status -> em.createQuery("select p from PluginFilePolicyEntity p where p.repository is not null "
                + "order by p.plugin,p.category",PluginFilePolicyEntity.class).getResultList().stream()
                .map(PluginFilePolicyEntity::view).toList());
    }

    public Policy save(Policy input) {
        String key = policyKey(input.pluginId(),input.category());
        if (input.folder() == null || input.repositoryId() == null || input.pendingMinutes() < 1
                || input.pendingMinutes() > 1440 || input.retentionDays() < 1 || input.retentionDays() > 3650)
            throw invalid();
        return tx.execute(status -> {
            var policy = em.find(PluginFilePolicyEntity.class,key,LockModeType.PESSIMISTIC_WRITE);
            if ((policy == null || policy.repository == null ? 0 : policy.revision) != input.revision()) throw conflict();
            boolean creating = policy == null;
            if (creating) policy = new PluginFilePolicyEntity(key,input.pluginId(),input.category());
            try {
                policy.repository = policies.attachmentDestination(input.repositoryId(),input.folder());
            } catch (IOException | SdkException failure) { throw unavailable(failure); }
            policy.folder = input.folder();
            policy.pendingMinutes = input.pendingMinutes();
            policy.retentionDays = input.retentionDays();
            policy.revision++;
            if (creating) em.persist(policy);
            return policy.view();
        });
    }

    public void remove(String plugin, String category, long revision) {
        tx.executeWithoutResult(status -> {
            var policy = requirePolicy(policyKey(plugin,category),true);
            if (policy.revision != revision) throw conflict();
            if (em.createQuery("select count(f) from PluginStoredFile f where f.policyKey=:key and f.repository is not null",
                    Long.class).setParameter("key",policy.key).getSingleResult() != 0)
                throw SummerException.withMessage(CommonReturnCode.CONFLICT,"该用途仍有附件或待清理的文件");
            policy.repository = null;
            policy.revision++;
        });
    }

    public Reference upload(Binding owner, String name, byte[] body, String idempotencyKey) {
        if (name == null || name.isBlank() || !name.equals(name.strip()) || name.length()>120
                || name.contains("/") || name.contains("\\") || name.contains(":") || name.matches("\\.{1,2}")
                || name.chars().anyMatch(Character::isISOControl) || body == null || body.length<1 || body.length>MAX_BYTES
                || idempotencyKey == null || !idempotencyKey.matches("[a-zA-Z0-9._:-]{1,128}")) throw invalid();
        String digest = DigestUtils.sha256Hex(body);
        String request = CacheScope.digest(owner.plugin(),owner.install(),owner.tenant(),owner.subject(),
                owner.policy(),idempotencyKey);
        // Reserve the private destination durably before the object store sees any bytes.
        String id = tx.execute(status -> {
            var policy = requirePolicy(owner.policy(),true);
            var prior = em.createQuery("select f from PluginStoredFile f where f.requestKey=:k",PluginStoredFile.class)
                    .setParameter("k",request).setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
            if (!prior.isEmpty()) {
                var row = prior.getFirst();
                if (!row.bindingKey.equals(owner.key()) || !row.digest.equals(digest) || !row.name.equals(name))
                    throw new SummerException(CommonReturnCode.IDEMPOTENCY_CONFLICT);
                return row.id;
            }
            var file = new PluginStoredFile(policy,owner.key(),request,name,digest,body.length,System.currentTimeMillis());
            em.persist(file);
            return file.id;
        });
        return tx.execute(status -> {
            var file = owned(owner,id);
            if (!available(file)) throw missing();
            if (file.state == RESERVED) {
                try {
                    // A retry after a crash may find the exact bytes already present.
                    try {
                        policies.attachmentContent(file);
                    } catch (java.io.FileNotFoundException | java.nio.file.NoSuchFileException
                             | software.amazon.awssdk.services.s3.model.NoSuchKeyException absent) {
                        policies.storeAttachment(file,body);
                    }
                    file.state = STAGED;
                } catch (IOException | SdkException failure) { throw unavailable(failure); }
            }
            return file.reference();
        });
    }

    public Reference link(Binding owner, String id) {
        return tx.execute(status -> {
            var file = owned(owner,id);
            if (!available(file) || file.state != STAGED && file.state != LINKED) throw missing();
            if (file.state == STAGED) {
                file.state = LINKED;
                file.due = System.currentTimeMillis() + file.retentionDays * 86400000L;
            }
            return file.reference();
        });
    }

    public List<Reference> list(Binding owner) {
        return tx.execute(status -> {
            requirePolicy(owner.policy(),false);
            return em.createQuery("select f from PluginStoredFile f where f.bindingKey=:binding and f.state=:state "
                    + "and f.due>:now order by f.created,f.id", PluginStoredFile.class)
                    .setParameter("binding",owner.key()).setParameter("state",LINKED)
                    .setParameter("now",System.currentTimeMillis()).getResultList().stream().map(PluginStoredFile::reference).toList();
        });
    }

    public Download download(Binding owner, String id) {
        return tx.execute(status -> {
            var file = owned(owner,id);
            if (file.state != LINKED || !available(file)) throw missing();
            try { return new Download(file.reference(),policies.attachmentContent(file)); }
            catch (IOException | SdkException failure) { throw unavailable(failure); }
        });
    }

    public void delete(Binding owner, String id) {
        tx.executeWithoutResult(status -> {
            var file = owned(owner,id);
            if (file.state == DELETED || file.state == DELETE_PENDING) return;
            file.state = DELETE_PENDING;
            file.due = System.currentTimeMillis();
        });
        erase(id,System.currentTimeMillis());
    }

    private PluginFilePolicyEntity requirePolicy(String key, boolean lock) {
        var policy = em.find(PluginFilePolicyEntity.class,key,lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE);
        if (policy == null || policy.repository == null)
            throw SummerException.withMessage(CommonReturnCode.FORBIDDEN,"未配置当前插件的附件存储用途");
        return policy;
    }

    private PluginStoredFile owned(Binding binding, String id) {
        requirePolicy(binding.policy(),false);
        var file = em.find(PluginStoredFile.class,id,LockModeType.PESSIMISTIC_WRITE);
        if (file == null || !file.id.equals(id) || !file.bindingKey.equals(binding.key())) throw missing();
        return file;
    }

    private static boolean available(PluginStoredFile file) {
        return file.due > System.currentTimeMillis() && file.state != DELETE_PENDING && file.state != DELETED;
    }

    /** Separate commits for the tombstone and external I/O. An interrupted deletion is safe to repeat. */
    void sweep(long now) {
        var due = tx.execute(status -> em.createQuery("select f.id from PluginStoredFile f where f.state<>:done and "
                + "f.due<=:now order by f.due,f.id",String.class).setParameter("done",DELETED).setParameter("now",now)
                .setMaxResults(64).getResultList());
        for (String id : due) {
            tx.executeWithoutResult(status -> {
                var file = em.find(PluginStoredFile.class,id,LockModeType.PESSIMISTIC_WRITE);
                if (file != null && file.state != DELETED && file.due <= now) file.state = DELETE_PENDING;
            });
            erase(id,now);
        }
    }

    private void erase(String id, long now) {
        tx.executeWithoutResult(status -> {
            var file = em.find(PluginStoredFile.class,id,LockModeType.PESSIMISTIC_WRITE);
            if (file == null || file.state != DELETE_PENDING || file.due > now) return;
            try {
                policies.deleteAttachment(file);
                file.state = DELETED;
                file.repository = null;
                file.name = "";
                file.folder = "";
            } catch (IOException | RuntimeException failed) {
                file.retries++;
                file.due = now + Math.min(3600L, 30L << Math.min(7,file.retries)) * 1000L;
                LoggerFactory.getLogger(PluginFileStore.class).warn("Plugin attachment deletion deferred: {} ({})",
                        id,failed.getClass().getSimpleName());
            }
        });
    }

    private static SummerException unavailable(Exception cause) {
        return SummerException.withMessage(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE,"插件附件存储不可用",cause);
    }
    private static SummerException conflict() { return new SummerException(CommonReturnCode.CONFLICT); }
    private static SummerException invalid() { return new SummerException(CommonReturnCode.INVALID_ARGUMENT); }
    private static SummerException missing() { return new SummerException(CommonReturnCode.NOT_FOUND); }
}
