package com.abluepoint.summer.sample.storage;

import com.abluepoint.summer.common.error.CommonErrorCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportErrorCode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.core.exception.SdkException;

@Service
public class FileStoragePolicies {
    public record AvatarPolicy(String repositoryId, String folder, long revision) {}
    public record IdentityPolicy(String repositoryId, String folder, long revision) {}
    public record ApplicationIconPolicy(String repositoryId, String folder, long revision) {}
    public record ApplicationIconLocation(String repositoryId, String key) {}
    public record IdentityImage(byte[] bytes, String extension) {}
    public record IdentityDocuments(String repositoryId, String portraitKey, String emblemKey) {}

    private static final int MAX_APPLICATION_ICON_BYTES = 256 * 1024;
    private static final Logger LOG = LoggerFactory.getLogger(FileStoragePolicies.class);

    private final JdbcTemplate db;
    private final FileRepositoryRegistry repositories;
    private final DefaultFileStoreManager files;
    private final TransactionTemplate iconCleanup;

    FileStoragePolicies(JdbcTemplate db, FileRepositoryRegistry repositories, DefaultFileStoreManager files,
            PlatformTransactionManager transactions) {
        this.db = db;
        this.repositories = repositories;
        this.files = files;
        this.iconCleanup = new TransactionTemplate(transactions);
        this.iconCleanup.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public AvatarPolicy avatar() {
        return db.queryForObject("""
                select repository_id, folder, revision from summer_avatar_storage_policy where id=1
                """, (row, index) -> new AvatarPolicy(row.getString(1), row.getString(2), row.getLong(3)));
    }

    @Transactional(rollbackFor = IOException.class)
    public AvatarPolicy saveAvatar(AvatarPolicy policy) throws IOException {
        repositories.lockRepository(policy.repositoryId()).orElseThrow(() ->
                SummerException.withMessage(CommonErrorCode.NOT_FOUND, "文件存储库不存在"));
        // Reserve enough space in the object key for a UUID filename and its extension.
        DefaultFileStoreManager.childKey(policy.folder(), "avatar-00000000-0000-0000-0000-000000000000.png");
        files.entries(policy.repositoryId(), policy.folder());
        int updated = db.update("""
                update summer_avatar_storage_policy set repository_id=?, folder=?, revision=revision+1
                where id=1 and revision=?
                """, policy.repositoryId(), policy.folder(), policy.revision());
        if (updated == 0)
            throw SummerException.withMessage(CommonErrorCode.CONFLICT, "存储策略已更新，请重新加载后再保存");
        return new AvatarPolicy(policy.repositoryId(), policy.folder(), policy.revision() + 1);
    }

    public IdentityPolicy identityDocument() {
        return db.queryForObject("""
                select repository_id, folder, revision from summer_identity_document_storage_policy where id=1
                """, (row, index) -> new IdentityPolicy(row.getString(1), row.getString(2), row.getLong(3)));
    }

    @Transactional(rollbackFor = IOException.class)
    public IdentityPolicy saveIdentityDocument(IdentityPolicy policy) throws IOException {
        repositories.lockRepository(policy.repositoryId()).orElseThrow(() ->
                SummerException.withMessage(CommonErrorCode.NOT_FOUND, "文件存储库不存在"));
        DefaultFileStoreManager.identityDocumentKey(policy.folder(), documentName(new UUID(0, 0), "portrait", ".jpg"));
        files.entries(policy.repositoryId(), policy.folder());
        int updated = db.update("""
                update summer_identity_document_storage_policy set repository_id=?, folder=?, revision=revision+1
                where id=1 and revision=?
                """, policy.repositoryId(), policy.folder(), policy.revision());
        if (updated == 0)
            throw SummerException.withMessage(CommonErrorCode.CONFLICT, "存储策略已更新，请重新加载后再保存");
        return new IdentityPolicy(policy.repositoryId(), policy.folder(), policy.revision() + 1);
    }

    public ApplicationIconPolicy applicationIcon() {
        return db.queryForObject("""
                select repository_id, folder, revision from summer_application_icon_storage_policy where id=1
                """, (row, index) -> new ApplicationIconPolicy(row.getString(1), row.getString(2), row.getLong(3)));
    }

    @Transactional(rollbackFor = IOException.class)
    public ApplicationIconPolicy saveApplicationIcon(ApplicationIconPolicy policy) throws IOException {
        repositories.lockRepository(policy.repositoryId()).orElseThrow(() ->
                SummerException.withMessage(CommonErrorCode.NOT_FOUND, "文件存储库不存在"));
        DefaultFileStoreManager.childKey(policy.folder(), applicationIconName(new UUID(0, 0)));
        files.entries(policy.repositoryId(), policy.folder());
        int updated = db.update("""
                update summer_application_icon_storage_policy set repository_id=?, folder=?, revision=revision+1
                where id=1 and revision=?
                """, policy.repositoryId(), policy.folder(), policy.revision());
        if (updated == 0)
            throw SummerException.withMessage(CommonErrorCode.CONFLICT, "存储策略已更新，请重新加载后再保存");
        return new ApplicationIconPolicy(policy.repositoryId(), policy.folder(), policy.revision() + 1);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public ApplicationIconLocation storeApplicationIcon(byte[] png) {
        var policy = applicationIcon();
        if (policy.repositoryId() == null) return null;
        var name = applicationIconName(UUID.randomUUID());
        var location = new ApplicationIconLocation(policy.repositoryId(),
                DefaultFileStoreManager.childKey(policy.folder(), name));
        try {
            files.upload(location.repositoryId(), policy.folder(), name, new ByteArrayInputStream(png), png.length);
        } catch (IOException | SdkException failure) {
            throw SummerException.withMessage(SampleTransportErrorCode.DEPENDENCY_UNAVAILABLE, "无法保存应用图标");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) removeApplicationIcon(location);
            }
        });
        return location;
    }

    public byte[] readApplicationIcon(ApplicationIconLocation location) {
        try (var input = files.read(location.repositoryId(), location.key())) {
            byte[] bytes = input.readNBytes(MAX_APPLICATION_ICON_BYTES + 1);
            return bytes.length <= MAX_APPLICATION_ICON_BYTES ? bytes : null;
        } catch (IOException | SdkException | SummerException failure) {
            LOG.warn("Application icon unavailable ({})", failure.getClass().getSimpleName());
            return null;
        }
    }

    public void removeApplicationIconAfterCommit(ApplicationIconLocation location) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) removeApplicationIcon(location);
            }
        });
    }

    private void removeApplicationIcon(ApplicationIconLocation location) {
        try {
            iconCleanup.executeWithoutResult(status -> {
                try {
                    files.delete(location.repositoryId(), location.key());
                } catch (IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            });
        } catch (RuntimeException failure) {
            LOG.warn("Unused application icon cleanup failed ({})", failure.getClass().getSimpleName());
        }
    }

    private static String applicationIconName(UUID id) {
        return "application-icon-" + id + ".png";
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public IdentityDocuments storeIdentityDocuments(IdentityImage portrait, IdentityImage emblem) throws IOException {
        var policy = identityDocument();
        if (policy.repositoryId() == null)
            throw SummerException.withMessage(CommonErrorCode.CONFLICT, "请联系管理员配置实名身份证存储位置");
        var repository = repositories.lockRepository(policy.repositoryId()).orElseThrow(() ->
                SummerException.withMessage(CommonErrorCode.CONFLICT, "实名身份证存储位置已变化，请重试"));
        var submission = UUID.randomUUID();
        var portraitKey = DefaultFileStoreManager.identityDocumentKey(policy.folder(), documentName(submission, "portrait", portrait.extension()));
        var emblemKey = DefaultFileStoreManager.identityDocumentKey(policy.folder(), documentName(submission, "emblem", emblem.extension()));
        var written = new ArrayList<String>(2);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status != STATUS_ROLLED_BACK) return;
                for (var key : written) {
                    try {
                        files.deleteIdentityDocument(repository, key);
                    } catch (IOException | RuntimeException failure) {
                        LoggerFactory.getLogger(FileStoragePolicies.class)
                                .warn("Identity document rollback cleanup failed ({})", failure.getClass().getSimpleName());
                    }
                }
            }
        });
        files.uploadIdentityDocument(repository, portraitKey, new ByteArrayInputStream(portrait.bytes()), portrait.bytes().length);
        written.add(portraitKey);
        files.uploadIdentityDocument(repository, emblemKey, new ByteArrayInputStream(emblem.bytes()), emblem.bytes().length);
        written.add(emblemKey);
        return new IdentityDocuments(policy.repositoryId(), portraitKey, emblemKey);
    }

    public java.io.InputStream readIdentityDocument(String repositoryId, String key) throws IOException {
        return files.readIdentityDocument(repositoryId, key);
    }

    public static boolean isIdentityDocumentKey(String key) {
        return DefaultFileStoreManager.isIdentityDocument(key.substring(key.lastIndexOf('/') + 1));
    }

    public Map<String, Instant> identityDocumentTimes(String repositoryId, String prefix) {
        String pattern = prefix.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        Map<String, Instant> times = new HashMap<>();
        db.query("""
                select portrait_key, emblem_key, submitted_at from summer_personal_identity_verification
                where repository_id=? and (portrait_key like ? escape '!' or emblem_key like ? escape '!')
                """, row -> {
            var submittedAt = row.getTimestamp("submitted_at").toInstant();
            for (String key : List.of(row.getString("portrait_key"), row.getString("emblem_key"))) {
                if (key.startsWith(prefix)) times.put(key, submittedAt);
            }
        }, repositoryId, pattern, pattern);
        return times;
    }

    public void removeIdentityDocumentsAfterCommit(IdentityDocuments documents) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try {
                    files.deleteIdentityDocument(documents.repositoryId(), documents.portraitKey());
                    files.deleteIdentityDocument(documents.repositoryId(), documents.emblemKey());
                } catch (IOException | RuntimeException failure) {
                    LoggerFactory.getLogger(FileStoragePolicies.class)
                            .warn("Superseded identity document cleanup failed ({})", failure.getClass().getSimpleName());
                }
            }
        });
    }

    private static String documentName(UUID submission, String side, String extension) {
        return DefaultFileStoreManager.IDENTITY_DOCUMENT_PREFIX + submission + "-" + side + extension;
    }
}
