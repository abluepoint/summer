package com.abluepoint.summer.sample.authorization.api.permission;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.annotation.FieldSource;
import com.abluepoint.summer.sample.storage.PluginFileStore;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionManagementGuard;
import com.abluepoint.summer.sample.storage.FileStoragePolicies;
import com.abluepoint.summer.sample.storage.FileStoragePolicies.ApplicationIconPolicy;
import com.abluepoint.summer.sample.storage.FileStoragePolicies.AvatarPolicy;
import com.abluepoint.summer.sample.storage.FileStoragePolicies.IdentityPolicy;
import com.abluepoint.summer.sample.storage.FileStoragePolicies.MailTemplateImagePolicy;
import com.abluepoint.summer.sample.storage.FileStoragePolicies.SystemLogoPolicy;
import com.abluepoint.summer.sample.storage.FileStoreManager;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.io.IOException;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/file-storage-policies")
public class FileStoragePolicyController {
    public record Configuration(AvatarPolicy avatar, IdentityPolicy identityDocument, ApplicationIconPolicy applicationIcon,
                                MailTemplateImagePolicy mailTemplateImages, SystemLogoPolicy systemLogo,
                                List<FileStoreManager.Choice> repositories,
                                List<PluginFileStore.Policy> pluginAttachments) {}

    private final FileStoragePolicies policies;
    private final FileStoreManager files;
    private final PluginFileStore pluginFiles;
    private final PermissionManagementGuard guard;

    public FileStoragePolicyController(FileStoragePolicies policies, FileStoreManager files, PermissionManagementGuard guard,
                                       PluginFileStore pluginFiles) {
        this.policies = policies;
        this.files = files;
        this.guard = guard;
        this.pluginFiles = pluginFiles;
    }

    @GetMapping
    public Configuration configuration(Authentication actor) {
        guard.require(Domain.platform(), actor, false);
        return new Configuration(policies.avatar(), policies.identityDocument(), policies.applicationIcon(),
                policies.mailTemplateImages(), policies.systemLogo(), files.choices(),pluginFiles.policies());
    }

    @Field(param = "pluginId", style = "pluginIdStyle", sources = FieldSource.JSON)
    @Field(param = "category", style = "pluginFileCategory", sources = FieldSource.JSON)
    @Field(param = "repositoryId", style = "fileRepositoryIdStyle", sources = FieldSource.JSON)
    @Field(param = "folder", style = "fileKeyStyle", sources = FieldSource.JSON)
    @Field(param = "pendingMinutes", style = "pluginFilePendingMinutes", sources = FieldSource.JSON)
    @Field(param = "retentionDays", style = "pluginFileRetentionDays", sources = FieldSource.JSON)
    @Field(param = "revision", style = "fileStoragePolicyRevisionStyle", sources = FieldSource.JSON)
    @PutMapping(value = "/plugin-attachments", consumes = "application/json")
    public PluginFileStore.Policy savePluginAttachments(Authentication actor, @RequestBody PluginFileStore.Policy policy) {
        guard.require(Domain.platform(),actor,true);
        return pluginFiles.save(policy);
    }

    @Field(param = "pluginId", style = "pluginIdStyle", sources = FieldSource.PARAM)
    @Field(param = "category", style = "pluginFileCategory", sources = FieldSource.PARAM)
    @Field(param = "revision", style = "fileStoragePolicyRevisionStyle", sources = FieldSource.PARAM)
    @DeleteMapping("/plugin-attachments")
    public boolean removePluginAttachments(Authentication actor, @RequestParam String pluginId, @RequestParam String category,
                                           @RequestParam long revision) {
        guard.require(Domain.platform(),actor,true);
        pluginFiles.remove(pluginId,category,revision);
        return true;
    }

    @Field(param = "id", style = "fileRepositoryIdStyle")
    @Field(param = "folder", style = "fileKeyStyle", required = false)
    @GetMapping("/repositories/{id}/folders")
    public List<String> folders(Authentication actor, @PathVariable String id,
            @RequestParam(defaultValue = "") String folder) {
        guard.require(Domain.platform(), actor, false);
        return PlatformFileController.access(() -> files.entries(id, folder).stream()
                .filter(FileStoreManager.Entry::folder).map(FileStoreManager.Entry::name).toList());
    }

    @Field(param = "repositoryId", style = "fileRepositoryIdStyle")
    @Field(param = "folder", style = "fileKeyStyle")
    @Field(param = "revision", style = "fileStoragePolicyRevisionStyle")
    @PutMapping("/avatar")
    public AvatarPolicy saveAvatar(Authentication actor, @RequestBody AvatarPolicy policy) throws IOException {
        guard.require(Domain.platform(), actor, true);
        return PlatformFileController.access(() -> policies.saveAvatar(policy));
    }

    @Field(param = "repositoryId", style = "fileRepositoryIdStyle")
    @Field(param = "folder", style = "fileKeyStyle")
    @Field(param = "revision", style = "fileStoragePolicyRevisionStyle")
    @PutMapping("/identity-document")
    public IdentityPolicy saveIdentityDocument(Authentication actor, @RequestBody IdentityPolicy policy) throws IOException {
        guard.require(Domain.platform(), actor, true);
        return PlatformFileController.access(() -> policies.saveIdentityDocument(policy));
    }

    @Field(param = "repositoryId", style = "fileRepositoryIdStyle")
    @Field(param = "folder", style = "fileKeyStyle")
    @Field(param = "revision", style = "fileStoragePolicyRevisionStyle")
    @PutMapping("/application-icon")
    public ApplicationIconPolicy saveApplicationIcon(Authentication actor, @RequestBody ApplicationIconPolicy policy) {
        guard.require(Domain.platform(), actor, true);
        return PlatformFileController.access(() -> policies.saveApplicationIcon(policy));
    }

    @Field(param = "repositoryId", style = "fileRepositoryIdStyle")
    @Field(param = "folder", style = "fileKeyStyle")
    @Field(param = "revision", style = "fileStoragePolicyRevisionStyle")
    @PutMapping("/mail-template-images")
    public MailTemplateImagePolicy saveMailTemplateImages(Authentication actor, @RequestBody MailTemplateImagePolicy policy) {
        guard.require(Domain.platform(), actor, true);
        return PlatformFileController.access(() -> policies.saveMailTemplateImages(policy));
    }

    @Field(param = "repositoryId", style = "fileRepositoryIdStyle")
    @Field(param = "folder", style = "fileKeyStyle")
    @Field(param = "revision", style = "fileStoragePolicyRevisionStyle")
    @PutMapping("/system-logo")
    public SystemLogoPolicy saveSystemLogo(Authentication actor, @RequestBody SystemLogoPolicy policy) {
        guard.require(Domain.platform(), actor, true);
        return PlatformFileController.access(() -> policies.saveSystemLogo(policy));
    }
}
