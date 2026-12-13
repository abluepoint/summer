package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.AuthUserService.requireActive;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.sample.storage.FileStoragePolicies;
import com.abluepoint.summer.sample.storage.FileStoreManager;
import com.abluepoint.summer.sample.storage.FileStoragePolicies.AvatarLocation;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.Optional;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Service
class PersonalAvatarService {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_EDGE = 2048;

    record Image(byte[] bytes, MediaType type) {}
    private static AvatarLocation avatar(AuthUser user) {
        return new AvatarLocation(user.avatarRepositoryId(), user.avatarKey());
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
        return read(avatar(requireActive(users.findByUsername(username))));
    }

    Optional<Image> readManaged(String username) {
        return read(avatar(AuthUserService.requireExisting(users.findByUsername(username))));
    }

    private Optional<Image> read(AvatarLocation avatar) {
        if (avatar.repositoryId() == null) return Optional.empty();
        try (var stream = files.read(avatar.repositoryId(), avatar.key())) {
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) return Optional.empty();
            return Optional.of(new Image(bytes, avatar.key().endsWith(".png") ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG));
        } catch (FileNotFoundException | NoSuchFileException missing) {
            return Optional.empty();
        } catch (SummerException missing) {
            if (CommonReturnCode.NOT_FOUND.equals(missing.returnCode())) return Optional.empty();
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
        transactions.executeWithoutResult(status -> {
            var user = lock(username, managed);
            var uploaded = policies.storeAvatar(image.bytes(), image.type().equals(MediaType.IMAGE_PNG) ? ".png" : ".jpg");
            policies.removeAvatarAfterCommit(avatar(user));
            user.avatar(uploaded.repositoryId(), uploaded.key());
        });
    }

    void delete(String username) {
        delete(username, false);
    }

    void deleteManaged(String username) {
        delete(username, true);
    }

    private void delete(String username, boolean managed) {
        transactions.executeWithoutResult(status -> {
            var user = lock(username, managed);
            policies.removeAvatarAfterCommit(avatar(user));
            user.avatar(null, null);
        });
    }

    private AuthUser lock(String username, boolean managed) {
        var user = users.lockByUsername(username);
        return managed ? AuthUserService.requireExisting(user) : requireActive(user);
    }

    private static Image image(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > MAX_BYTES)
            throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "请选择不超过 2 MB 的头像图片");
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
        return SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "请选择长宽均不超过 2048 像素的 PNG 或 JPEG 图片");
    }

    private static SummerException unavailable() {
        return SummerException.withMessage(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE, "头像存储暂不可用，请联系管理员");
    }
}
