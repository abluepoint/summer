package com.abluepoint.summer.sample.storage;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import static java.nio.charset.StandardCharsets.UTF_8;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service("fileStoreManager")
public class DefaultFileStoreManager implements FileStoreManager {
    static final String IDENTITY_DOCUMENT_PREFIX = ".summer-identity-document-";
    private final FileRepositoryRegistry registry;
    private final FileEntryCreations creations;
    private final LocalFileStorage local;
    private final S3FileStorage s3;
    private final JpaQueries db;

    DefaultFileStoreManager(FileRepositoryRegistry registry, FileEntryCreations creations, LocalFileStorage local,
            S3FileStorage s3, JpaQueries db) {
        this.registry = registry;
        this.creations = creations;
        this.local = local;
        this.s3 = s3;
        this.db = db;
    }

    private FileStorage storage(Type type) {
        return switch (type) {
            case LOCAL -> local;
            case S3 -> s3;
        };
    }

    @Override
    @Transactional(rollbackFor = IOException.class)
    public Repository register(String name, Type type, String path) throws IOException {
        return register(name, type, path, null, null);
    }

    @Override
    @Transactional(rollbackFor = IOException.class)
    public Repository register(String name, Type type, String path, String accessKeyId, String secretAccessKey) throws IOException {
        return register(name, type, path, accessKeyId, secretAccessKey, false);
    }

    @Override
    @Transactional(rollbackFor = IOException.class)
    public Repository register(String name, Type type, String path, String accessKeyId, String secretAccessKey,
                               boolean createBucket) throws IOException {
        if (name == null || name.isBlank() || name.strip().length() > 100 || type == null || path == null
                || !path.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}"))
            throw invalid("请输入有效的名称和存储位置");
        boolean hasCredentials = accessKeyId != null || secretAccessKey != null;
        if (createBucket && type != Type.S3) throw invalid("仅 S3 存储库支持创建存储桶");
        if (hasCredentials && type != Type.S3) throw invalid("仅 S3 存储库支持认证密钥");
        FileRepositoryEntity repo;
        try {
            repo = registry.saveAndFlush(new FileRepositoryEntity(name.strip(), type, path));
        } catch (DataIntegrityViolationException failure) {
            if (failure.getCause() instanceof ConstraintViolationException constraint
                    && constraint.getKind() == ConstraintViolationException.ConstraintKind.UNIQUE)
                throw SummerException.withMessage(CommonReturnCode.CONFLICT, "名称或存储位置已注册");
            throw failure;
        }
        if (hasCredentials || createBucket) s3.setCredentials(repo, accessKeyId, secretAccessKey);
        if (createBucket) s3.createAndVerifyBucket(repo);
        else storage(type).prepare(repo);
        return repo.toRepository();
    }

    @Override
    @Transactional
    public void unregister(String id) {
        try {
            if (registry.removeRegistration(id) == 0) throw missing();
        } catch (DataIntegrityViolationException inUse) {
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "存储库正在使用，请检查文件存储策略与项目绑定");
        }
    }

    @Override
    @Transactional(rollbackFor = IOException.class)
    public void updateCredentials(String id, String accessKeyId, String secretAccessKey) throws IOException {
        var repo = repository(id);
        if (repo.type() != Type.S3) throw invalid("仅 S3 存储库支持认证密钥");
        s3.setCredentials(repo, accessKeyId, secretAccessKey);
        s3.prepare(repo);
    }

    private FileRepositoryEntity repository(String id) {
        return registry.findById(id).orElseThrow(DefaultFileStoreManager::missing);
    }

    private static SummerException missing() {
        return SummerException.withMessage(CommonReturnCode.NOT_FOUND, "文件存储库不存在");
    }

    private static SummerException invalid(String message) {
        return SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, message);
    }

    private static void validateKey(String key) {
        validateKey(key, false);
    }

    private static void validateKey(String key, boolean identityDocument) {
        if (key == null || key.isBlank() || key.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 1024
                || key.contains("\\") || key.contains(":") || key.chars().anyMatch(Character::isISOControl))
            throw invalid("对象名必须是有效的相对路径");
        for (String part : key.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..") || part.startsWith(".upload-")
                    || isPluginObject(part) || (!identityDocument && isIdentityDocument(part)))
                throw invalid("对象路径包含无效的文件名");
        }
    }

    private static final String PLUGIN_PRIVATE_PREFIX = ".summer-plugin-attachment-";

    private static boolean isPluginObject(String name) {
        return name.regionMatches(true,0,PLUGIN_PRIVATE_PREFIX,0,PLUGIN_PRIVATE_PREFIX.length());
    }

    static String pluginObjectKey(String folder, String id) {
        if (!folder.isEmpty()) validateKey(folder);
        String name = PLUGIN_PRIVATE_PREFIX + java.util.UUID.fromString(id) + ".bin";
        var key = folder.isEmpty() ? name : folder + "/" + name;
        if (key.getBytes(UTF_8).length > 1024) throw invalid("插件附件目录过长");
        return key;
    }

    void storePluginObject(PluginStoredFile file, byte[] bytes) throws IOException {
        storage(file.repository.type()).upload(file.repository,pluginObjectKey(file.folder,file.id),
                new java.io.ByteArrayInputStream(bytes),bytes.length);
    }

    InputStream readPluginObject(PluginStoredFile file) throws IOException {
        String key = pluginObjectKey(file.folder,file.id);
        return file.repository.type() == Type.LOCAL ? local.readAttachment(file.repository,key)
                : storage(file.repository.type()).read(file.repository,key);
    }

    void deletePluginObject(PluginStoredFile file) throws IOException {
        storage(file.repository.type()).delete(file.repository,pluginObjectKey(file.folder,file.id));
    }

    static boolean isIdentityDocument(String name) {
        return name.regionMatches(true, 0, IDENTITY_DOCUMENT_PREFIX, 0, IDENTITY_DOCUMENT_PREFIX.length());
    }

    static String identityDocumentKey(String folder, String name) {
        if (!folder.isEmpty()) validateKey(folder);
        if (!isIdentityDocument(name) || name.contains("/")) throw invalid("证件材料文件名无效");
        var key = folder.isEmpty() ? name : folder + "/" + name;
        validateKey(key, true);
        return key;
    }

    void uploadIdentityDocument(FileRepositoryEntity repo, String key, InputStream input, long size) throws IOException {
        storage(repo.type()).upload(repo, key, input, size);
    }

    InputStream readIdentityDocument(String id, String key) throws IOException {
        int slash = key.lastIndexOf('/');
        identityDocumentKey(slash < 0 ? "" : key.substring(0, slash), key.substring(slash + 1));
        var repo = repository(id);
        return storage(repo.type()).read(repo, key);
    }

    void deleteIdentityDocument(String id, String key) throws IOException {
        deleteIdentityDocument(repository(id), key);
    }

    void deleteIdentityDocument(FileRepositoryEntity repo, String key) throws IOException {
        storage(repo.type()).delete(repo, key);
    }

    @Override
    @Transactional(rollbackFor = IOException.class)
    public void write(String id, String key, InputStream input, long size) throws IOException {
        validateKey(key);
        if (size < 0) throw invalid("文件大小不能为负数");
        var repo = registry.lockRepository(id).orElseThrow(DefaultFileStoreManager::missing);
        requireUnreferencedSystemLogo(id, key);
        requireUnreferencedMailTemplateImage(id, key);
        storage(repo.type()).write(repo, key, input, size);
    }

    @Override
    public InputStream read(String id, String key) throws IOException {
        validateKey(key);
        var repo = repository(id);
        return storage(repo.type()).read(repo, key);
    }

    @Override
    public byte[] readRange(String id, String key, long offset, int length) throws IOException {
        validateKey(key);
        if (offset < 0 || length <= 0 || length > 64 * 1024 || offset > Long.MAX_VALUE - length) {
            throw invalid("读取窗口无效");
        }
        var repo = repository(id);
        if (repo.type() == Type.S3) return s3.readRange(repo, key, offset, length);
        try (var input = local.read(repo, key)) {
            try {
                input.skipNBytes(offset);
            } catch (java.io.EOFException pastEnd) {
                return new byte[0];
            }
            return input.readNBytes(length);
        }
    }

    @Override
    @Transactional(rollbackFor = IOException.class)
    public void delete(String id, String key) throws IOException {
        deleteEntry(id, key, false);
    }

    @Override
    @Transactional(rollbackFor = IOException.class)
    public void deleteEmptyFolder(String id, String key) throws IOException {
        deleteEntry(id, key, true);
    }

    private void deleteEntry(String id, String key, boolean folder) throws IOException {
        validateKey(key);
        var repo = registry.lockRepository(id).orElseThrow(DefaultFileStoreManager::missing);
        if (!folder) {
            requireUnreferencedSystemLogo(id, key);
            requireUnreferencedMailTemplateImage(id, key);
        }
        int slash = key.lastIndexOf('/');
        String parent = slash < 0 ? "" : key.substring(0, slash);
        creations.remove(FileEntryCreation.directoryKey(repo, parent), key.substring(slash + 1).getBytes(UTF_8), folder);
        if (folder) storage(repo.type()).deleteEmptyFolder(repo, key);
        else storage(repo.type()).delete(repo, key);
    }

    private void requireUnreferencedMailTemplateImage(String repositoryId, String key) {
        String name = key.substring(key.lastIndexOf('/') + 1);
        String prefix = FileStoragePolicies.MAIL_TEMPLATE_IMAGE_PREFIX;
        int extension = prefix.length() + 36;
        if (name.length() <= extension || name.charAt(extension) != '.'
                || !name.regionMatches(true, 0, prefix, 0, prefix.length())) return;
        String id = name.substring(prefix.length(), extension).toLowerCase(Locale.ROOT);
        // Read the current reference while holding the same repository lock as the upload.
        if (!db.queryForList("""
                select id from summer_mail_template_image where id=? and repository_id=? and lower(object_key)=lower(?) for update
                """, String.class, id, repositoryId, key).isEmpty())
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "图片仍在邮件模板中使用，请先在模板中移除");
    }

    private void requireUnreferencedSystemLogo(String repositoryId, String key) {
        String name = key.substring(key.lastIndexOf('/') + 1);
        String prefix = FileStoragePolicies.SYSTEM_LOGO_PREFIX;
        if (!name.regionMatches(true, 0, prefix, 0, prefix.length())) return;
        if (!db.queryForList("""
                select id from summer_system_settings
                where id=1 and logo_repository_id=? and lower(logo_key)=lower(?) for update
                """, Integer.class, repositoryId, key).isEmpty())
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "该 Logo 正在使用，请先在系统设置中移除或更换");
    }

    @Override
    public Repository describeRepository(String id) {
        return repository(id).toRepository();
    }

    @Override
    public List<Choice> choices() {
        return registry.findAllByOrderByNameAscIdAsc().stream().map(r -> new Choice(r.id(), r.name())).toList();
    }

    @Override
    public List<Entry> entries(String id, String folder) throws IOException {
        return entries(id, folder, Map::of);
    }

    @Override
    public List<Entry> entries(String id, String folder, Supplier<Map<String, Instant>> identityDocumentTimes) throws IOException {
        if (!folder.isEmpty()) validateKey(folder);
        var repo = repository(id);
        var entries = storage(repo.type()).entries(repo, folder);
        var visibleDocuments = entries.stream().anyMatch(Entry::identityDocument)
                ? identityDocumentTimes.get() : Map.<String, Instant>of();
        String prefix = folder.isEmpty() ? "" : folder + "/";
        var records = new HashMap<String, FileEntryCreation>();
        for (var record : creations.findByDirectory(FileEntryCreation.directoryKey(repo, folder)))
            records.put(record.entryKey(), record);
        return entries.stream().filter(entry -> !isPluginObject(entry.name()))
                .filter(entry -> !isIdentityDocument(entry.name())
                || entry.identityDocument() && visibleDocuments.containsKey(prefix + entry.name())).map(entry -> {
            if (entry.identityDocument())
                return new Entry(entry.name(), false, entry.size(), entry.createdBy(),
                        visibleDocuments.get(prefix + entry.name()));
            var record = records.get(entry.name() + (entry.folder() ? "/" : ""));
            return record == null ? entry : record.describe(entry);
        }).sorted(java.util.Comparator.comparing(Entry::folder).reversed().thenComparing(Entry::name)).toList();
    }

    private void recordCreation(FileRepositoryEntity repo, String folder, String name, boolean isFolder) {
        var actor = SecurityContextHolder.getContext().getAuthentication();
        String creator = actor != null && actor.isAuthenticated() && !(actor instanceof AnonymousAuthenticationToken)
                ? actor.getName() : null;
        var directory = FileEntryCreation.directoryKey(repo, folder);
        var entryName = name.getBytes(UTF_8);
        // Physical storage may have been cleaned up outside the platform.
        creations.remove(directory, entryName, isFolder);
        creations.saveAndFlush(new FileEntryCreation(directory, entryName, isFolder, creator));
    }

    static String childKey(String folder, String name) {
        if (name == null || name.contains("/")) throw invalid("请输入单个文件或文件夹名称");
        if (!folder.isEmpty()) validateKey(folder);
        var key = folder.isEmpty() ? name : folder + "/" + name;
        validateKey(key);
        return key;
    }

    private String newKey(FileRepositoryEntity repo, String folder, String name) throws IOException {
        var key = childKey(folder, name);
        if (storage(repo.type()).entries(repo, folder).stream().anyMatch(entry -> entry.name().equals(name)))
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "已存在同名文件或文件夹");
        return key;
    }

    @Override
    @Transactional(rollbackFor = IOException.class)
    public void createFolder(String id, String folder, String name) throws IOException {
        var repo = registry.lockRepository(id).orElseThrow(DefaultFileStoreManager::missing);
        var key = newKey(repo, folder, name);
        validateKey(key + "/x"); // A folder must be able to contain a child key.
        recordCreation(repo, folder, name, true);
        storage(repo.type()).createFolder(repo, key);
    }

    @Override
    @Transactional(rollbackFor = IOException.class)
    public void upload(String id, String folder, String name, InputStream input, long size) throws IOException {
        var repo = registry.lockRepository(id).orElseThrow(DefaultFileStoreManager::missing);
        var key = newKey(repo, folder, name);
        recordCreation(repo, folder, name, false);
        storage(repo.type()).upload(repo, key, input, size);
    }

    @Override
    public List<Summary> list() {
        return registry.findAllByOrderByNameAscIdAsc().stream()
                .map(repo -> storage(repo.type()).summary(repo))
                .toList();
    }
}
