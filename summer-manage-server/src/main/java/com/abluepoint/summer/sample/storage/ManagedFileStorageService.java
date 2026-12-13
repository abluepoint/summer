package com.abluepoint.summer.sample.storage;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Service
class ManagedFileStorageService implements FileStorageService {
    private final FileStoreManager manager;

    ManagedFileStorageService(FileStoreManager manager) {
        this.manager = manager;
    }

    @Override
    public Repository repository(String repositoryId) throws IOException {
        return bind(repositoryId, false);
    }

    @Override
    public Repository sharedRepository(String repositoryId) throws IOException {
        return bind(repositoryId, true);
    }

    private Repository bind(String id, boolean shared) throws IOException {
        if (id == null || id.isBlank()) throw failure(ReturnCode.INVALID_REQUEST);
        var registration = perform(() -> manager.describeRepository(id));
        if (shared && registration.type() != FileStoreManager.Type.S3) {
            throw ReturnCode.REFUSED.failure("所选存储库不支持多实例共享");
        }
        // Delegate to the injected manager so its repository locking and transactions apply.
        return new ManagedRepository(manager, registration.id());
    }

    private record ManagedRepository(FileStoreManager manager, String id) implements Repository {
        @Override
        public List<Entry> list(String folder) throws IOException {
            requireFolder(folder);
            return perform(() -> manager.entries(id, folder).stream().map(entry ->
                    new Entry(entry.name(), entry.folder(), entry.size(), entry.createdBy(), entry.createdAt())).toList());
        }

        @Override
        public void createFolder(String folder, String name) throws IOException {
            requireFolder(folder);
            perform(() -> manager.createFolder(id, folder, name));
        }

        @Override
        public void upload(String folder, String name, InputStream input, long size) throws IOException {
            requireFolder(folder);
            requireContent(input, size);
            perform(() -> manager.upload(id, folder, name, input, size));
        }

        @Override
        public void write(String key, InputStream input, long size) throws IOException {
            requireContent(input, size);
            perform(() -> manager.write(id, key, input, size));
        }

        @Override
        public InputStream read(String key) throws IOException {
            return perform(() -> manager.read(id, key));
        }

        @Override
        public byte[] readRange(String key, long offset, int length) throws IOException {
            return perform(() -> manager.readRange(id, key, offset, length));
        }

        @Override
        public void deleteEmptyFolder(String key) throws IOException {
            perform(() -> manager.deleteEmptyFolder(id, key));
        }

        @Override
        public void delete(String key) throws IOException {
            perform(() -> manager.delete(id, key));
        }
    }

    private static void requireFolder(String folder) throws IOException {
        if (folder == null) throw failure(ReturnCode.INVALID_REQUEST);
    }

    private static void requireContent(InputStream input, long size) throws IOException {
        if (input == null || size < 0) throw failure(ReturnCode.INVALID_REQUEST);
    }

    private static void perform(StorageAction action) throws IOException {
        perform(() -> {
            action.run();
            return null;
        });
    }

    private static <T> T perform(StorageCall<T> call) throws IOException {
        try {
            return call.run();
        } catch (FileNotFoundException | NoSuchFileException missing) {
            throw failure(ReturnCode.NOT_FOUND);
        } catch (FileAlreadyExistsException | DirectoryNotEmptyException conflict) {
            throw failure(ReturnCode.CONFLICT);
        } catch (AccessDeniedException denied) {
            throw failure(ReturnCode.REFUSED);
        } catch (SummerException error) {
            var code = error.returnCode();
            if (code == CommonReturnCode.NOT_FOUND) throw failure(ReturnCode.NOT_FOUND);
            if (code == CommonReturnCode.CONFLICT) throw failure(ReturnCode.CONFLICT);
            if (code == CommonReturnCode.INVALID_ARGUMENT) throw failure(ReturnCode.INVALID_REQUEST);
            if (code == CommonReturnCode.FORBIDDEN) throw failure(ReturnCode.REFUSED);
            throw failure(ReturnCode.IO_ERROR);
        } catch (S3Exception error) {
            throw failure(switch (error.statusCode()) {
                case 403 -> ReturnCode.REFUSED;
                case 404 -> ReturnCode.NOT_FOUND;
                case 409, 412 -> ReturnCode.CONFLICT;
                default -> ReturnCode.IO_ERROR;
            });
        } catch (DataAccessException | TransactionException | SdkException | IOException error) {
            throw failure(ReturnCode.IO_ERROR);
        }
    }

    private static IOException failure(ReturnCode code) {
        return code.failure(switch (code) {
            case INVALID_REQUEST -> "文件存储请求无效";
            case NOT_FOUND -> "存储库、文件或目录不存在";
            case CONFLICT -> "文件或目录状态冲突";
            case REFUSED -> "文件存储操作被拒绝";
            case IO_ERROR -> "文件存储操作未完成";
        });
    }

    @FunctionalInterface
    private interface StorageCall<T> {
        T run() throws IOException;
    }

    @FunctionalInterface
    private interface StorageAction {
        void run() throws IOException;
    }
}
