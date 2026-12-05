package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.AuthUserService.requireActive;

import com.abluepoint.summer.common.error.CommonErrorCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportErrorCode;
import com.abluepoint.summer.sample.storage.FileStoragePolicies;
import com.abluepoint.summer.sample.storage.FileStoreManager;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Service
class PersonalAvatarService {
    private static final Logger LOG = LoggerFactory.getLogger(PersonalAvatarService.class);
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_EDGE = 2048;

    record Image(byte[] bytes, MediaType type) {}
    private record Reference(String repository, String key) {
        Reference(AuthUser user) {
            this(user.avatarRepositoryId(), user.avatarKey());
        }
    }

    private final AuthUserRepository users;
    private final FileStoragePolicies policies;
    private final FileStoreManager files;
    private final TransactionTemplate transactions;

    PersonalAvatarService(AuthUserRepository users, FileStoragePolicies policies, FileStoreManager files,
                          PlatformTransactionManager transactions) {
        this.users = users;
        this.policies = policies;
        this.files = files;
        this.transactions = new TransactionTemplate(transactions);
    }

    Optional<Image> read(String username) {
        return read(new Reference(requireActive(users.findByUsername(username))));
    }

    Optional<Image> readManaged(String username) {
        return read(new Reference(AuthUserService.requireExisting(users.findByUsername(username))));
    }

    private Optional<Image> read(Reference avatar) {
        if (avatar.repository() == null) return Optional.empty();
        try (var stream = files.read(avatar.repository(), avatar.key())) {
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) return Optional.empty();
            return Optional.of(new Image(bytes, avatar.key().endsWith(".png") ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG));
        } catch (FileNotFoundException | NoSuchFileException missing) {
            return Optional.empty();
        } catch (SummerException missing) {
            if (CommonErrorCode.NOT_FOUND.equals(missing.errorCode())) return Optional.empty();
            throw missing;
        } catch (S3Exception failure) {
            if (failure.statusCode() == 404) return Optional.empty();
            throw unavailable();
        } catch (IOException | SdkException failure) {
            throw unavailable();
        }
    }

    void upload(String username, MultipartFile file) {
        upload(username, file, false);
    }

    void uploadManaged(String username, MultipartFile file) {
        upload(username, file, true);
    }

    private void upload(String username, MultipartFile file, boolean managed) {
        var image = image(file);
        String name = "avatar-" + UUID.randomUUID() + (image.type().equals(MediaType.IMAGE_PNG) ? ".png" : ".jpg");
        var rolledBackUpload = new AtomicReference<Reference>();
        Reference previous;
        try {
            previous = transactions.execute(status -> {
                var user = lock(username, managed);
                var policy = policies.avatar();
                if (policy.repositoryId() == null)
                    throw SummerException.withMessage(CommonErrorCode.CONFLICT, "请联系管理员配置个人用户头像存储策略");
                var uploaded = new Reference(policy.repositoryId(),
                        policy.folder().isEmpty() ? name : policy.folder() + "/" + name);
                try (var stream = new ByteArrayInputStream(image.bytes())) {
                    files.upload(policy.repositoryId(), policy.folder(), name, stream, image.bytes().length);
                } catch (IOException | SdkException failure) {
                    throw unavailable();
                }
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status == STATUS_ROLLED_BACK) rolledBackUpload.set(uploaded);
                    }
                });
                var old = new Reference(user);
                user.avatar(uploaded.repository(), uploaded.key());
                return old;
            });
        } catch (RuntimeException unavailable) {
            remove(rolledBackUpload.get());
            throw unavailable;
        }
        remove(previous);
    }

    void delete(String username) {
        delete(username, false);
    }

    void deleteManaged(String username) {
        delete(username, true);
    }

    private void delete(String username, boolean managed) {
        var previous = transactions.execute(status -> {
            var user = lock(username, managed);
            var current = new Reference(user);
            user.avatar(null, null);
            return current;
        });
        remove(previous);
    }

    private AuthUser lock(String username, boolean managed) {
        var user = users.lockByUsername(username);
        return managed ? AuthUserService.requireExisting(user) : requireActive(user);
    }

    private void remove(Reference avatar) {
        if (avatar == null || avatar.repository() == null) return;
        try {
            files.delete(avatar.repository(), avatar.key());
        } catch (IOException | RuntimeException failure) {
            LOG.warn("An unreferenced personal avatar could not be removed ({})", failure.getClass().getSimpleName());
        }
    }

    private static Image image(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > MAX_BYTES)
            throw SummerException.withMessage(CommonErrorCode.INVALID_ARGUMENT, "请选择不超过 2 MB 的头像图片");
        try {
            byte[] bytes = file.getBytes();
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw invalidImage();
                var reader = readers.next();
                try {
                    var type = switch (reader.getFormatName()) {
                        case "png" -> MediaType.IMAGE_PNG;
                        case "JPEG", "jpeg" -> MediaType.IMAGE_JPEG;
                        default -> throw invalidImage();
                    };
                    reader.setInput(input, true, true);
                    if (reader.getWidth(0) > MAX_EDGE || reader.getHeight(0) > MAX_EDGE) throw invalidImage();
                    reader.read(0);
                    return new Image(bytes, type);
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | IllegalArgumentException invalid) {
            throw invalidImage();
        }
    }

    private static SummerException invalidImage() {
        return SummerException.withMessage(CommonErrorCode.INVALID_ARGUMENT, "请选择长宽均不超过 2048 像素的 PNG 或 JPEG 图片");
    }

    private static SummerException unavailable() {
        return SummerException.withMessage(SampleTransportErrorCode.DEPENDENCY_UNAVAILABLE, "头像存储暂不可用，请联系管理员");
    }
}
