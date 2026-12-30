package com.abluepoint.summer.sample.storage;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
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
import com.abluepoint.summer.sample.persistence.JpaQueries;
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
    private interface Policy {
        String repositoryId();
        String folder();
        long revision();
    }

    @FunctionalInterface
    private interface PolicyFactory<P extends Policy> {
        P create(String repositoryId, String folder, long revision);
    }

    private record Destination<P extends Policy>(String table, String sampleName, PolicyFactory<P> factory) {}

    private static final UUID SAMPLE = new UUID(0, 0);
    public record AvatarLocation(String repositoryId, String key) {}
    public record AvatarPolicy(String repositoryId, String folder, long revision) implements Policy {}
    public record IdentityPolicy(String repositoryId, String folder, long revision) implements Policy {}
    public record ApplicationIconPolicy(String repositoryId, String folder, long revision) implements Policy {}
    public record ApplicationIconLocation(String repositoryId, String key) {}
    public record SystemLogoPolicy(String repositoryId, String folder, long revision) implements Policy {}
    public record SystemLogoLocation(String repositoryId, String key) {}
    public record MailTemplateImagePolicy(String repositoryId, String folder, long revision) implements Policy {}
    public record MailTemplateImageLocation(String repositoryId, String key) {}
    public record IdentityImage(byte[] bytes, String extension) {}
    public record IdentityDocuments(String repositoryId, String portraitKey, String emblemKey) {}

    private static final int MAX_APPLICATION_ICON_BYTES = 256 * 1024;
    static final String SYSTEM_LOGO_PREFIX = "system-logo-";
    public static final int MAX_MAIL_TEMPLATE_IMAGE_BYTES = 512 * 1024;
    static final String MAIL_TEMPLATE_IMAGE_PREFIX = "mail-template-image-";
    private static final Logger LOG = LoggerFactory.getLogger(FileStoragePolicies.class);

    private final JpaQueries db;
    private final FileRepositoryRegistry repositories;
    private final DefaultFileStoreManager files;
    private final TransactionTemplate fileCleanup;

    FileStoragePolicies(JpaQueries db, FileRepositoryRegistry repositories, DefaultFileStoreManager files,
            PlatformTransactionManager transactions) {
        this.db = db;
        this.repositories = repositories;
        this.files = files;
        this.fileCleanup = new TransactionTemplate(transactions);
        this.fileCleanup.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    FileRepositoryEntity attachmentDestination(String repository, String folder) throws IOException {
        FileRepositoryEntity current = repositories.lockRepository(repository).orElseThrow(() ->
                SummerException.withMessage(CommonReturnCode.NOT_FOUND,"插件文件库不存在"));
        DefaultFileStoreManager.pluginObjectKey(folder,SAMPLE.toString());
        files.entries(repository,folder);
        return current;
    }

    void storeAttachment(PluginStoredFile file, byte[] bytes) throws IOException {
        files.storePluginObject(file,bytes);
    }

    byte[] attachmentContent(PluginStoredFile file) throws IOException {
        try (var input = files.readPluginObject(file)) {
            byte[] bytes = input.readNBytes(file.bytes+1);
            if (bytes.length != file.bytes || !org.apache.commons.codec.digest.DigestUtils.sha256Hex(bytes).equals(file.digest))
                throw new IOException("Stored attachment differs from its reference");
            return bytes;
        }
    }

    void deleteAttachment(PluginStoredFile file) throws IOException {
        try {
            // Never remove an unrelated object, even when storage was replaced outside Summer.
            attachmentContent(file);
        } catch (java.io.FileNotFoundException | java.nio.file.NoSuchFileException
                 | software.amazon.awssdk.services.s3.model.NoSuchKeyException absent) {
            return;
        }
        files.deletePluginObject(file);
    }

    private <P extends Policy> P read(Destination<P> destination) {
        return db.queryForObject("select repository_id, folder, revision from " + destination.table() + " where id=1",
                (row, index) -> destination.factory().create(row.getString(1), row.getString(2), row.getLong(3)));
    }

    private <P extends Policy> P save(Destination<P> destination, P policy) throws IOException {
        repositories.lockRepository(policy.repositoryId()).orElseThrow(() ->
                SummerException.withMessage(CommonReturnCode.NOT_FOUND, "文件存储库不存在"));
        // Validate the complete object key, including the longest generated filename.
        if (destination == IDENTITY)
            DefaultFileStoreManager.identityDocumentKey(policy.folder(), destination.sampleName());
        else
            DefaultFileStoreManager.childKey(policy.folder(), destination.sampleName());
        files.entries(policy.repositoryId(), policy.folder());
        int updated = db.update("update " + destination.table()
                + " set repository_id=?, folder=?, revision=revision+1 where id=1 and revision=?",
                policy.repositoryId(), policy.folder(), policy.revision());
        if (updated == 0)
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "存储策略已更新，请重新加载后再保存");
        return destination.factory().create(policy.repositoryId(), policy.folder(), policy.revision() + 1);
    }

    private static final Destination<AvatarPolicy> AVATAR =
            new Destination<>("summer_avatar_storage_policy", "avatar-" + SAMPLE + ".png", AvatarPolicy::new);

    public AvatarPolicy avatar() { return read(AVATAR); }

    @Transactional(rollbackFor = IOException.class)
    public AvatarPolicy saveAvatar(AvatarPolicy policy) throws IOException {
        return save(AVATAR, policy);
    }

    private static final Destination<IdentityPolicy> IDENTITY =
            new Destination<>("summer_identity_document_storage_policy", documentName(SAMPLE, "portrait", ".jpg"), IdentityPolicy::new);

    public IdentityPolicy identityDocument() { return read(IDENTITY); }

    @Transactional(rollbackFor = IOException.class)
    public IdentityPolicy saveIdentityDocument(IdentityPolicy policy) throws IOException {
        return save(IDENTITY, policy);
    }

    private static final Destination<ApplicationIconPolicy> APPLICATION_ICON =
            new Destination<>("summer_application_icon_storage_policy", applicationIconName(SAMPLE), ApplicationIconPolicy::new);

    public ApplicationIconPolicy applicationIcon() { return read(APPLICATION_ICON); }

    @Transactional(rollbackFor = IOException.class)
    public ApplicationIconPolicy saveApplicationIcon(ApplicationIconPolicy policy) throws IOException {
        return save(APPLICATION_ICON, policy);
    }

    private static final Destination<SystemLogoPolicy> SYSTEM_LOGO =
            new Destination<>("summer_system_logo_storage_policy", systemLogoName(SAMPLE), SystemLogoPolicy::new);

    public SystemLogoPolicy systemLogo() { return read(SYSTEM_LOGO); }

    @Transactional(rollbackFor = IOException.class)
    public SystemLogoPolicy saveSystemLogo(SystemLogoPolicy policy) throws IOException {
        return save(SYSTEM_LOGO, policy);
    }

    private static final Destination<MailTemplateImagePolicy> MAIL_TEMPLATE_IMAGE =
            new Destination<>("summer_mail_template_image_policy", MAIL_TEMPLATE_IMAGE_PREFIX + SAMPLE + ".jpeg", MailTemplateImagePolicy::new);

    public MailTemplateImagePolicy mailTemplateImages() { return read(MAIL_TEMPLATE_IMAGE); }

    @Transactional(rollbackFor = IOException.class)
    public MailTemplateImagePolicy saveMailTemplateImages(MailTemplateImagePolicy policy) throws IOException {
        return save(MAIL_TEMPLATE_IMAGE, policy);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public ApplicationIconLocation storeApplicationIcon(byte[] png) {
        var policy = applicationIcon();
        if (policy.repositoryId() == null)
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "请先在「文件管理 → 文件存储策略」中配置应用图标存储库");
        return new ApplicationIconLocation(policy.repositoryId(),
                upload(policy, applicationIconName(UUID.randomUUID()), png, "应用图标"));
    }

    public byte[] readApplicationIcon(ApplicationIconLocation location) {
        return readPng(location.repositoryId(), location.key(), "Application icon");
    }

    private byte[] readPng(String repositoryId, String key, String purpose) {
        try (var input = files.read(repositoryId, key)) {
            byte[] bytes = input.readNBytes(MAX_APPLICATION_ICON_BYTES + 1);
            return bytes.length <= MAX_APPLICATION_ICON_BYTES ? bytes : null;
        } catch (IOException | SdkException | SummerException failure) {
            LOG.warn("{} unavailable ({})", purpose, failure.getClass().getSimpleName());
            return null;
        }
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public AvatarLocation storeAvatar(byte[] bytes, String extension) {
        var policy = avatar();
        if (policy.repositoryId() == null)
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "请联系管理员配置个人用户头像存储策略");
        return new AvatarLocation(policy.repositoryId(), upload(policy, "avatar-" + UUID.randomUUID() + extension, bytes, "头像"));
    }

    private String upload(Policy policy, String name, byte[] bytes, String use) {
        String key = DefaultFileStoreManager.childKey(policy.folder(), name);
        try {
            files.upload(policy.repositoryId(), policy.folder(), name, new ByteArrayInputStream(bytes), bytes.length);
        } catch (IOException | SdkException failure) {
            throw SummerException.withMessage(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE, "无法保存" + use);
        }
        cleanupOn(TransactionSynchronization.STATUS_ROLLED_BACK, policy.repositoryId(), key, use);
        return key;
    }

    public void removeApplicationIconAfterCommit(ApplicationIconLocation location) {
        cleanupOn(TransactionSynchronization.STATUS_COMMITTED, location.repositoryId(), location.key(), "应用图标");
    }

    public void removeAvatarAfterCommit(AvatarLocation location) {
        if (location.repositoryId() != null)
            cleanupOn(TransactionSynchronization.STATUS_COMMITTED, location.repositoryId(), location.key(), "头像");
    }

    private void cleanupOn(int outcome, String repositoryId, String key, String use) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == outcome) removeManagedFile(repositoryId, key, use);
            }
        });
    }

    private void removeManagedFile(String repositoryId, String key, String use) {
        try {
            fileCleanup.executeWithoutResult(status -> {
                try {
                    files.delete(repositoryId, key);
                } catch (IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            });
        } catch (RuntimeException failure) {
            LOG.warn("Unused {} cleanup failed ({})", use, failure.getClass().getSimpleName());
        }
    }

    private static String applicationIconName(UUID id) {
        return "application-icon-" + id + ".png";
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public SystemLogoLocation storeSystemLogo(byte[] png) {
        var policy = systemLogo();
        if (policy.repositoryId() == null)
            throw SummerException.withMessage(CommonReturnCode.CONFLICT,
                    "系统 Logo 存储库未配置，请先在「文件管理 → 文件存储策略」中配置");
        return new SystemLogoLocation(policy.repositoryId(), upload(policy, systemLogoName(UUID.randomUUID()), png, "系统 Logo"));
    }

    public byte[] readSystemLogo(SystemLogoLocation location) {
        return readPng(location.repositoryId(), location.key(), "System logo");
    }

    public void removeSystemLogoAfterCommit(SystemLogoLocation location) {
        cleanupOn(TransactionSynchronization.STATUS_COMMITTED, location.repositoryId(), location.key(), "系统 Logo");
    }

    private static String systemLogoName(UUID id) {
        return SYSTEM_LOGO_PREFIX + id + ".png";
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public MailTemplateImageLocation storeMailTemplateImage(MailTemplateImagePolicy policy, UUID id,
            String extension, byte[] bytes) {
        var name = MAIL_TEMPLATE_IMAGE_PREFIX + id + "." + extension;
        return new MailTemplateImageLocation(policy.repositoryId(), upload(policy, name, bytes, "邮件模板图片"));
    }

    public byte[] readMailTemplateImage(MailTemplateImageLocation location) {
        try (var input = files.read(location.repositoryId(), location.key())) {
            return input.readNBytes(MAX_MAIL_TEMPLATE_IMAGE_BYTES + 1);
        } catch (IOException | SdkException failure) {
            throw SummerException.withMessage(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE, "无法读取邮件模板图片");
        }
    }

    public void removeMailTemplateImagesAfterCommit(List<MailTemplateImageLocation> locations) {
        for (var location : locations)
            cleanupOn(TransactionSynchronization.STATUS_COMMITTED, location.repositoryId(), location.key(), "邮件模板图片");
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public IdentityDocuments storeIdentityDocuments(IdentityImage portrait, IdentityImage emblem) throws IOException {
        var policy = identityDocument();
        if (policy.repositoryId() == null)
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "请联系管理员配置实名身份证存储位置");
        var repository = repositories.lockRepository(policy.repositoryId()).orElseThrow(() ->
                SummerException.withMessage(CommonReturnCode.CONFLICT, "实名身份证存储位置已变化，请重试"));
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
        String pattern = JpaQueries.prefix(prefix);
        Map<String, Instant> times = new HashMap<>();
        db.query("""
                select portrait_key, emblem_key, submitted_at from summer_personal_identity_verification
                where repository_id=? and (portrait_key like ? escape '!' or emblem_key like ? escape '!')
                """, row -> {
            var submittedAt = row.getInstant("submitted_at");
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
