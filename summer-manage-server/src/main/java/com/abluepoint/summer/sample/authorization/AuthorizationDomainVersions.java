package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.stereotype.Service;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.function.LongFunction;

/** Uses the primary transactional database, never a Redis or token version. */
@Service
public class AuthorizationDomainVersions {
    private final JpaQueries db;
    private final TransactionTemplate predicate;
    private final TransactionTemplate diagnostic;
    AuthorizationDomainVersions(JpaQueries db, PlatformTransactionManager transactions) {
        this.db = db;
        predicate = fresh(transactions); predicate.setReadOnly(true);
        diagnostic = fresh(transactions);
    }
    private static TransactionTemplate fresh(PlatformTransactionManager transactions) {
        var tx = new TransactionTemplate(transactions);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return tx;
    }
    record State(String mode, long revision, Long catalogRevision) {}
    State current(Domain domain) {
        var rows = db.query("select engine_mode, revision from summer_authorization_domain where domain_key = ?",
                (rs, n) -> {
                    String mode = rs.getString(1);
                    Long revision = rs.getObject(2, Long.class);
                    if (revision == null || revision < 0 || !("LEGACY".equals(mode) || "MANAGED".equals(mode)))
                        throw new AccessDeniedException("Unconfirmed authorization domain state");
                    return new State(mode, revision, null);
                }, domain.key());
        if (rows.size() != 1) throw new AccessDeniedException("Unconfirmed authorization domain state");
        var state = rows.getFirst();
        if (!Domain.platform().equals(domain) && "MANAGED".equals(state.mode())) {
            var catalog = db.queryForList("select revision from summer_authorization_domain where domain_key='PLATFORM:platform' and engine_mode='MANAGED'", Long.class);
            return new State(state.mode(), state.revision(), catalog.isEmpty() ? null : catalog.getFirst());
        }
        return state;
    }
    /** False means an explicitly persisted LEGACY mode, never absent or unknown state. */
    public boolean managed(Domain domain) {
        try {
            // Navigation and policy evaluation already read a fresh snapshot per statement.
            // Suspending each of these readers to borrow another connection can exhaust the pool.
            if (TransactionSynchronizationManager.isActualTransactionActive()
                    && TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                    && Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                            .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) {
                return "MANAGED".equals(current(domain).mode());
            }
            // Keep uncommitted writes and repeatable-read snapshots out of authorization.
            return Boolean.TRUE.equals(predicate.execute(tx -> "MANAGED".equals(current(domain).mode())));
        } catch (org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException e) {
            throw unavailable();
        }
    }
    private record Read<T>(boolean stable, T value) {}
    /**
     * Diagnostic reads may take existing catalog/publication locks, so this RC transaction is not
     * read-only. Callbacks must not update the domain or execute business DML, and may return only
     * materialized projections. Catalog preparation happens before this transaction; no domain
     * write lock is acquired after a catalog lock.
     */
    public <T> T readManaged(Domain domain, LongFunction<T> query) {
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                Read<T> read = diagnostic.execute(tx -> {
                    var before = current(domain);
                    if (!"MANAGED".equals(before.mode()))
                        throw new AccessDeniedException("Managed authorization domain required");
                    T value = query.apply(before.revision());
                    return new Read<>(before.equals(current(domain)), value);
                });
                if (read != null && read.stable()) return read.value();
            }
            throw new AccessDeniedException("Authorization changed during diagnostic read");
        } catch (org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException e) {
            throw unavailable();
        }
    }
    private static com.abluepoint.summer.common.error.SummerException unavailable() {
        return com.abluepoint.summer.common.error.SummerException.withMessage(
                com.abluepoint.summer.sample.error.SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE,
                "The authoritative authorization store is unavailable");
    }
    /** Joins the business/outbox transaction: rollback cannot publish a newer revision. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void advance(Domain domain) {
        if (db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?"
                + " and engine_mode in ('LEGACY','MANAGED') and revision>=0", domain.key()) != 1)
            throw new AccessDeniedException("Unconfirmed authorization domain state");
    }
}
