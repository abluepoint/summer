package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.validate.FieldValues;
import com.abluepoint.summer.mvc.request.ServletRequestIdAccessor;
import com.abluepoint.summer.sample.authorization.application.permission.InterfaceOperationService;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionManagementGuard;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.sample.storage.FileStoragePolicies;
import com.abluepoint.summer.sample.storage.FileStoreManager;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.sample.storage.ResumableFileUploads;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.util.List;
import java.util.Map;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.S3Exception;

@RestController
@RequestMapping("/api/v1/platform/files")
public class PlatformFileController {
    private final FileStoreManager files;
    private final PermissionManagementGuard guard;
    private final FileStoragePolicies storagePolicies;
    private final InterfaceOperationService operations;

    private final ResumableFileUploads uploads;
    private final HttpServletRequest request;
    private final HttpServletResponse response;

    public PlatformFileController(FileStoreManager files, PermissionManagementGuard guard, ResumableFileUploads uploads,
                                  FileStoragePolicies storagePolicies, InterfaceOperationService operations,
                                  HttpServletRequest request, HttpServletResponse response) {
        this.uploads = uploads;
        this.request = request;
        this.response = response;
        this.files = files;
        this.guard = guard;
        this.storagePolicies = storagePolicies;
        this.operations = operations;
    }

    @GetMapping
    public List<FileStoreManager.Choice> repositories(Authentication actor) {
        guard.require(Domain.platform(), actor, false);
        return files.choices();
    }

    @Field(param = "id", style = "fileRepositoryIdStyle")
    @Field(param = "folder", style = "fileKeyStyle", required = false)
    @GetMapping("/{id}/entries")
    public List<FileStoreManager.Entry> entries(Authentication actor, @PathVariable String id,
                                                @RequestParam(defaultValue = "") String folder) throws IOException {
        guard.require(Domain.platform(), actor, false);
        return access(() -> files.entries(id, folder, () -> canReadIdentityDocuments(actor)
                ? storagePolicies.identityDocumentTimes(id, folder.isEmpty() ? "" : folder + "/")
                : Map.of()));
    }

    @Field(param = "id", style = "fileRepositoryIdStyle")
    @Field(param = "folder", style = "fileKeyStyle", required = false)
    @Field(param = "name", style = "fileKeyStyle")
    @PostMapping("/{id}/folders")
    public Map<String, Boolean> createFolder(Authentication actor, @PathVariable String id,
            @RequestParam(defaultValue = "") String folder, @RequestParam String name) throws IOException {
        guard.require(Domain.platform(), actor, true);
        return access(() -> {
            files.createFolder(id, folder, name);
            return Map.of("created", true);
        });
    }

    @Field(param = "id", style = "fileRepositoryIdStyle")
    @Field(param = "folder", style = "fileKeyStyle", required = false)
    @Field(param = "uploadId", style = "fileUploadIdStyle", required = false)
    @Field(param = "size", style = "requestLongParameterStyle", required = false)
    @Field(param = "offset", style = "requestLongParameterStyle", required = false)
    @PostMapping(value = "/{id}/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Boolean> upload(Authentication actor, @PathVariable String id,
            @RequestParam(defaultValue = "") String folder, @RequestPart MultipartFile file) throws IOException {
        guard.require(Domain.platform(), actor, true);
        try (var input = file.getInputStream()) {
            return access(() -> {
                // Managed grants reference the signature of this existing multipart handler.
                var fields = FieldValues.from(request);
                if (fields.contains("uploadId") || fields.contains("size") || fields.contains("offset")) {
                    String uploadId = fields.get("uploadId", String.class);
                    Long size = fields.get("size", Long.class);
                    Long offset = fields.get("offset", Long.class);
                    if (uploadId == null || size == null || fields.contains("offset") && offset == null)
                        throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "缺少上传标识或文件大小");
                    var progress = uploads.receive(actor.getName(), id, folder, file.getOriginalFilename(), uploadId,
                            size, offset, input, file.getSize());
                    response.setHeader("Upload-Offset", Long.toString(progress.offset()));
                    return Map.of("uploaded", progress.uploaded());
                }
                files.upload(id, folder, file.getOriginalFilename(), input, file.getSize());
                return Map.of("uploaded", true);
            });
        }
    }

    @Field(param = "id", style = "fileRepositoryIdStyle")
    @Field(param = "key", style = "fileKeyStyle")
    @Field(param = "digestOnly", style = "mvcBooleanParameterStyle", required = false)
    @GetMapping("/{id}/download")
    @RawResponse
    public void download(Authentication actor, @PathVariable String id, @RequestParam String key,
                         HttpServletResponse response) throws IOException {
        guard.require(Domain.platform(), actor, false);
        boolean identityDocument = FileStoragePolicies.isIdentityDocumentKey(key);
        if (identityDocument) {
            if (!canReadIdentityDocuments(actor)) throw new AccessDeniedException("Identity document permission required");
            if (!storagePolicies.identityDocumentTimes(id, key).containsKey(key))
                throw SummerException.withMessage(CommonReturnCode.NOT_FOUND, "身份证附件不存在");
            response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
        }
        try (var input = access(() -> identityDocument
                ? storagePolicies.readIdentityDocument(id, key)
                : files.read(id, key))) {
            if (Boolean.TRUE.equals(FieldValues.from(request).get("digestOnly", Boolean.class))) {
                response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
                response.setHeader("X-Summer-SHA256", org.apache.commons.codec.digest.DigestUtils.sha256Hex(input));
                response.setStatus(HttpStatus.NO_CONTENT.value());
                return;
            }
            response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                    .filename(key.substring(key.lastIndexOf('/') + 1), StandardCharsets.UTF_8).build().toString());
            input.transferTo(response.getOutputStream());
        }
    }

    private boolean canReadIdentityDocuments(Authentication actor) {
        if (actor.getAuthorities().stream().noneMatch(a -> "SCOPE_platform.capabilities.read".equals(a.getAuthority())))
            return false;
        String action = "identity.platform.identityDocument";
        try {
            return Boolean.TRUE.equals(operations.qualify(Domain.platform(), actor, List.of(action),
                    ServletRequestIdAccessor.requestId(request)).get(action));
        } catch (AccessDeniedException denied) {
            return false;
        }
    }

    @Field(param = "id", style = "fileRepositoryIdStyle")
    @Field(param = "key", style = "fileKeyStyle")
    @DeleteMapping("/{id}/entries")
    public Map<String, Boolean> deleteFile(Authentication actor, @PathVariable String id, @RequestParam String key) {
        guard.require(Domain.platform(), actor, true);
        return access(() -> {
            // A trailing slash explicitly addresses the folder, including on S3 where
            // an object and a prefix may share the same display name.
            if (key.endsWith("/")) files.deleteEmptyFolder(id, key.substring(0, key.length() - 1));
            else files.delete(id, key);
            return Map.of("deleted", true);
        });
    }

    interface StorageCall<T> { T run() throws IOException; }

    static <T> T access(StorageCall<T> call) {
        try {
            return call.run();
        } catch (IOException | SdkException failure) {
            throw storageError(failure);
        }
    }

    private static SummerException storageError(Exception failure) {
        if (failure instanceof java.nio.file.DirectoryNotEmptyException)
            return SummerException.withMessage(CommonReturnCode.CONFLICT, "文件夹非空，请先清空文件夹");
        if (failure instanceof NoSuchFileException || failure instanceof FileNotFoundException
                || failure instanceof S3Exception s3 && s3.statusCode() == 404)
            return SummerException.withMessage(CommonReturnCode.NOT_FOUND, "文件或文件夹不存在");
        if (failure instanceof FileAlreadyExistsException || failure instanceof S3Exception s3 && s3.statusCode() == 412)
            return SummerException.withMessage(CommonReturnCode.CONFLICT, "已存在同名文件或文件夹");
        return SummerException.withMessage(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE, "无法访问文件存储库");
    }
}
