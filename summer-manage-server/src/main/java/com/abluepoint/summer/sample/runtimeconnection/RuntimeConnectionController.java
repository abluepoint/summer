package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.mvc.validate.FieldValues;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/enterprises/{enterpriseId}/runtime-connections")
@PreAuthorize("isAuthenticated()")
class RuntimeConnectionController {
    private final RuntimeConnectionService service;
    private final RequestIdAccessor requestId;

    RuntimeConnectionController(RuntimeConnectionService service, RequestIdAccessor requestId) {
        this.service = service;
        this.requestId = requestId;
    }

    @GetMapping @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    ApiResponse<List<RuntimeConnectionService.View>> list(@PathVariable String enterpriseId, Authentication actor) {
        return ApiResponse.success(service.list(enterpriseId, actor), requestId.currentRequestId());
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE) @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "name", style = "runtimeConnectionNameStyle")
    @Field(param = "provider", style = "runtimeConnectionProviderStyle")
    @Field(param = "maxConcurrency", required = false, style = "runtimeMaxConcurrencyStyle")
    ResponseEntity<ApiResponse<RuntimeConnectionService.Credential>> create(@PathVariable String enterpriseId,
            @RequestBody Create body, Authentication actor) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(service.create(enterpriseId, body.name(), body.provider(), body.maxConcurrency(), actor), requestId.currentRequestId()));
    }

    @PatchMapping(value = "/{runtimeId}", consumes = MediaType.APPLICATION_JSON_VALUE) @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "runtimeId", style = "applicationIdStyle")
    @Field(param = "enabled", required = false, style = "runtimeConnectionEnabledStyle")
    @Field(param = "maxConcurrency", required = false, style = "runtimeMaxConcurrencyStyle")
    @Field(param = "maintenance", required = false, style = "runtimeConnectionEnabledStyle")
    @Field(param = "name", required = false, style = "runtimeConnectionNameStyle")
    @Field(param = "repositoryId", required = false, style = "fileRepositoryIdStyle")
    @Field(param = "repositoryDirectory", required = false, style = "fileKeyStyle")
    @Field(param = "localDirectory", required = false, style = "runtimeLocalDirectoryStyle")
    @Field(param = "clearLocalDirectory", required = false, style = "runtimeConnectionEnabledStyle")
    @Field(param = "clearDirectoryMapping", required = false, style = "runtimeConnectionEnabledStyle")
    ApiResponse<RuntimeConnectionService.View> setEnabled(@PathVariable String enterpriseId, @PathVariable String runtimeId,
            @RequestBody Status status, Authentication actor) {
        return ApiResponse.success(service.update(enterpriseId, runtimeId, status, actor), requestId.currentRequestId());
    }

    @DeleteMapping("/{runtimeId}") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "runtimeId", style = "applicationIdStyle")
    ApiResponse<Boolean> delete(@PathVariable String enterpriseId, @PathVariable String runtimeId, Authentication actor) {
        service.delete(enterpriseId, runtimeId, actor);
        return ApiResponse.success(true, requestId.currentRequestId());
    }

    @PostMapping("/{runtimeId}:rotate") @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "runtimeId", style = "applicationIdStyle")
    ResponseEntity<ApiResponse<RuntimeConnectionService.Credential>> rotate(@PathVariable String enterpriseId,
            @PathVariable String runtimeId, Authentication actor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(service.rotate(enterpriseId, runtimeId, actor), requestId.currentRequestId()));
    }

    record Create(String name, String provider, Integer maxConcurrency) {}
    record Status(Boolean enabled, Boolean maintenance, String name, String repositoryId,
                  String repositoryDirectory, String localDirectory, Boolean clearDirectoryMapping, Boolean clearLocalDirectory,
                  Integer maxConcurrency) {}
}

@RestController
class RuntimeCheckInController {
    static final String CHECK_IN = "/api/v1/public/runtime-connections/{runtimeId}/check-in";
    static final String FILES_PROTOCOL = "X-Summer-Project-Files";
    static final String FILE_REQUEST_ID = "X-Summer-File-Request";
    private static final int MAX_FILE_RESULT = 8 * 1024 * 1024;
    private final RuntimeConnectionService service;

    RuntimeCheckInController(RuntimeConnectionService service) {
        this.service = service;
    }

    @PostMapping(CHECK_IN) @RawResponse
    @Field(param = "runtimeId", style = "applicationIdStyle")
    @Field(param = "localDirectory", required = false, style = "runtimeLocalDirectoryStyle")
    @Field(param = "defaultFilePath", required = false, style = "runtimeLocalDirectoryStyle")
    ResponseEntity<byte[]> checkIn(@PathVariable String runtimeId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = FILES_PROTOCOL, required = false) String protocol,
            @RequestHeader(value = FILE_REQUEST_ID, required = false) UUID fileRequest,
            HttpServletRequest request) throws IOException {
        if (protocol == null && fileRequest == null) {
            var fields = FieldValues.from(request);
            String directory = fields.get("localDirectory", String.class);
            String legacy = fields.get("defaultFilePath", String.class);
            if (directory != null && legacy != null && !directory.equals(legacy)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上报的运行时本机目录不一致");
            }
            service.checkIn(runtimeId, authorization, directory != null ? directory : legacy);
            return noContent();
        }
        if (!"1".equals(protocol)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件运行时协议无效");
        if (fileRequest != null) {
            receiveResult(runtimeId, authorization, fileRequest, request);
            return noContent();
        }
        var work = service.claimFiles(runtimeId, authorization);
        if (work == null) return noContent();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header(FILE_REQUEST_ID, work.id().toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).body(work.payload());
    }

    private void receiveResult(String runtimeId, String authorization, UUID requestId, HttpServletRequest request)
            throws IOException {
        if (!service.expectsFileResult(runtimeId, authorization, requestId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        if (!MediaType.APPLICATION_OCTET_STREAM_VALUE.equals(request.getContentType())) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        }
        if (request.getContentLengthLong() > MAX_FILE_RESULT) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        }
        byte[] result = request.getInputStream().readNBytes(MAX_FILE_RESULT + 1);
        if (result.length == 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (result.length > MAX_FILE_RESULT) throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        if (!service.completeFileResult(runtimeId, authorization, requestId, result)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
    }

    private ResponseEntity<byte[]> noContent() {
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

}

@Configuration(proxyBeanMethods = false)
class RuntimeCheckInSecurity {
    @Bean
    @Order(1)
    SecurityFilterChain runtimeCheckInSecurityFilterChain(HttpSecurity http) throws Exception {
        return http.securityMatcher(RuntimeCheckInController.CHECK_IN)
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.POST, RuntimeCheckInController.CHECK_IN).permitAll()
                        .anyRequest().denyAll())
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .build();
    }
}
