package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** The server resolves the runtime from an owned project. Only relative paths leave this controller. */
@RestController
@PreAuthorize("isAuthenticated()")
@RequestMapping("/api/v1/enterprises/{enterpriseId}/agent-executions/projects/{projectId}/files")
public class AgentProjectFilesController {
    private final ExecutionProjects projects;
    private final AgentProjectLookup lookup;
    private final ProjectFiles files;
    private final BusinessResourceAccess access;

    AgentProjectFilesController(ExecutionProjects projects, ProjectFiles files, BusinessResourceAccess access,
                                AgentExecutionProfiles profiles) {
        this.projects = projects;
        this.lookup = new AgentProjectLookup(profiles, projects);
        this.files = files;
        this.access = access;
    }

    @GetMapping("/mapping")
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    public ExecutionProjects.Project mapping(@PathVariable("enterpriseId") String tenant,
                                             @PathVariable("projectId") UUID id, Authentication actor) {
        // Synchronization still requires a persisted repository mapping.
        return projects.get(owner(tenant, actor), id).requireActive();
    }

    private AgentExecutionSessions.Owner owner(String tenant, Authentication actor) {
        if (!access.requirePreservingDenial(Domain.tenant(tenant), actor, "项目文件权限不足", "enterprise.agent-execution.run"))
            throw new AccessDeniedException("项目文件权限不足");
        return new AgentExecutionSessions.Owner(tenant, actor.getName());
    }

    private ProjectFiles.ProjectRef project(String tenant, UUID id, Authentication actor) {
        return lookup.fileProject(owner(tenant, actor), id);
    }

    private static List<String> parts(String path) {
        return path.isEmpty() ? List.of() : List.of(path.split("/", -1));
    }

    @ModelAttribute
    void noCache(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    @Field(param = "folder", style = "fileKeyStyle", required = false)
    public List<ProjectFiles.Entry> list(@PathVariable String enterpriseId, @PathVariable UUID projectId,
                                         @RequestParam(defaultValue = "") String folder, Authentication actor) {
        return invoke(() -> files.list(project(enterpriseId, projectId, actor), actor, parts(folder)));
    }

    @GetMapping("/preview")
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    @Field(param = "key", style = "fileKeyStyle")
    public ProjectFiles.Preview preview(@PathVariable String enterpriseId, @PathVariable UUID projectId,
                                        @RequestParam String key, Authentication actor) {
        return invoke(() -> files.preview(project(enterpriseId, projectId, actor), actor, parts(key)));
    }

    @GetMapping("/read")
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    @Field(param = "key", style = "fileKeyStyle")
    @Field(param = "offset", style = "fileStoragePolicyRevisionStyle")
    public ProjectFiles.ReadResult read(@PathVariable String enterpriseId, @PathVariable UUID projectId,
                                        @RequestParam String key, @RequestParam long offset, Authentication actor) {
        return invoke(() -> files.read(project(enterpriseId, projectId, actor), actor, parts(key), offset, 64 * 1024));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "projectId", style = "applicationIdStyle")
    @Field(param = "folder", style = "fileKeyStyle", required = false)
    public ProjectFiles.Entry add(@PathVariable String enterpriseId, @PathVariable UUID projectId,
                                  @RequestParam(defaultValue = "") String folder, @RequestPart MultipartFile file,
                                  Authentication actor) {
        var ref = project(enterpriseId, projectId, actor);
        if (file.getSize() > 8 * 1024 * 1024 || file.getOriginalFilename() == null)
            throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "请选择不超过 8 MiB 的文件");
        var path = new java.util.ArrayList<>(parts(folder));
        path.add(file.getOriginalFilename());
        return invoke(() -> files.addFile(ref, actor, path, file.getBytes()));
    }

    @FunctionalInterface
    private interface Operation<T> {
        T run() throws IOException;
    }

    private static <T> T invoke(Operation<T> operation) {
        try {
            return operation.run();
        } catch (IOException error) {
            if (error.getCause() instanceof SummerException cause) throw cause;
            throw new SummerException(ProjectFiles.ReturnCode.IO_ERROR);
        }
    }
}
