package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.mvc.error.MvcReturnCode;
import com.abluepoint.summer.sample.development.RemoteCodexChannel;
import com.abluepoint.summer.common.response.ApiResponse;
import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.mvc.request.RequestIdAccessor;
import com.abluepoint.summer.mvc.validate.FieldValues;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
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
import tools.jackson.databind.json.JsonMapper;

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

    // Management requests use the application envelope. Check-in and streaming remain separate protocols.
    @org.springframework.web.bind.annotation.ExceptionHandler(ResponseStatusException.class)
    @RawResponse
    ResponseEntity<ApiResponse<Void>> rejected(ResponseStatusException error) {
        int status = error.getStatusCode().value();
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(ApiResponse.<Void>failure(MvcReturnCode.forStatus(status), error.getReason())
                        .withRequestId(requestId.currentRequestId()));
    }

    @GetMapping @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    ApiResponse<List<RuntimeConnectionService.View>> list(@PathVariable String enterpriseId, Authentication actor) {
        return ApiResponse.success(service.list(enterpriseId, actor), requestId.currentRequestId());
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE) @RawResponse
    @Field(param = "enterpriseId", style = "requestTextStyle")
    @Field(param = "name", required = false, style = "runtimeConnectionNameStyle")
    @Field(param = "provider", required = false, style = "runtimeConnectionProviderStyle")
    @Field(param = "maxConcurrency", required = false, style = "runtimeMaxConcurrencyStyle")
    @Field(param = "repositoryId", required = false, style = "fileRepositoryIdStyle")
    @Field(param = "repositoryDirectory", required = false, style = "fileKeyStyle")
    @Field(param = "localDirectory", required = false, style = "runtimeLocalDirectoryStyle")
    @Field(param = "appServerAddress", required = false, style = "runtimeAppServerAddressStyle")
    @Field(param = "ratholePairId", required = false, style = "ratholeId")
    @Field(param = "appServerForwardId", required = false, style = "ratholeId")
    ResponseEntity<ApiResponse<RuntimeConnectionService.Credential>> create(@PathVariable String enterpriseId,
            @RequestBody Create body, Authentication actor) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(service.create(enterpriseId, body, actor), requestId.currentRequestId()));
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
    @Field(param = "appServerAddress", required = false, style = "runtimeAppServerAddressStyle")
    @Field(param = "ratholePairId", required = false, style = "ratholeId")
    @Field(param = "appServerForwardId", required = false, style = "ratholeId")
    @Field(param = "clearAppServer", required = false, style = "runtimeConnectionEnabledStyle")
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

    record Create(String name, String provider, Integer maxConcurrency,
                  String repositoryId, String repositoryDirectory, String localDirectory,
                  String appServerAddress, String ratholePairId, String appServerForwardId) {
        Create(String name, String provider, Integer maxConcurrency, String repositoryId, String repositoryDirectory,
               String localDirectory) {
            this(name, provider, maxConcurrency, repositoryId, repositoryDirectory, localDirectory, null, null, null);
        }
    }
    record Status(Boolean enabled, Boolean maintenance, String name, String repositoryId,
                  String repositoryDirectory, String localDirectory, Boolean clearDirectoryMapping, Boolean clearLocalDirectory,
                  Integer maxConcurrency, String appServerAddress, String ratholePairId, Boolean clearAppServer,
                  String appServerForwardId) {
        Status(Boolean enabled, Boolean maintenance, String name, String repositoryId, String repositoryDirectory,
               String localDirectory, Boolean clearDirectoryMapping, Boolean clearLocalDirectory, Integer maxConcurrency) {
            this(enabled, maintenance, name, repositoryId, repositoryDirectory, localDirectory, clearDirectoryMapping,
                    clearLocalDirectory, maxConcurrency, null, null, null, null);
        }
    }
}

@RestController
class RuntimeCheckInController {
    static final String CHECK_IN = "/api/v1/public/runtime-connections/{runtimeId}/check-in";
    static final String APP_SERVER_FORWARD = "/api/v1/public/runtime-connections/{runtimeId}/app-server-forward";
    static final String FILES_PROTOCOL = "X-Summer-Project-Files";
    static final String FILE_REQUEST_ID = "X-Summer-File-Request";
    private static final int MAX_FILE_RESULT = 8 * 1024 * 1024;
    private final RuntimeConnectionService service;

    RuntimeCheckInController(RuntimeConnectionService service) {
        this.service = service;
    }

    @PutMapping(value = APP_SERVER_FORWARD, consumes = MediaType.APPLICATION_JSON_VALUE) @RawResponse
    @Field(param = "runtimeId", style = "applicationIdStyle")
    @Field(param = "appServerAddress", style = "runtimeAppServerAddressStyle")
    ResponseEntity<com.abluepoint.summer.sample.connection.RatholeConnections.RuntimeForward> reportAppServer(
            @PathVariable String runtimeId,
            @RequestBody AppServerReport report,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.reportAppServer(runtimeId, authorization, report.appServerAddress()));
    }

    record AppServerReport(String appServerAddress) {}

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

@RestController
class RuntimeCodexController {
    private static final String CODEX = "/api/v1/public/runtime-connections/{runtimeId}/codex";
    static final String COMMANDS = CODEX + "/commands";
    static final String EVENTS = CODEX + "/events";
    private static final String CLIENT_HEADER = "X-Codex-Client";
    private static final String SESSION_HEADER = "X-Codex-Session";
    private static final int MAX_EXCHANGE = 8 * 1024 * 1024;
    private final RuntimeConnectionService service;
    private final RemoteCodexChannel channel;
    private final JsonMapper json = JsonMapper.builder().build();

    RuntimeCodexController(RuntimeConnectionService service, RemoteCodexChannel channel) {
        this.service = service;
        this.channel = channel;
    }

    @GetMapping(value = COMMANDS, produces = MediaType.TEXT_EVENT_STREAM_VALUE) @RawResponse
    @Field(param = "runtimeId", style = "applicationIdStyle")
    ResponseEntity<StreamingResponseBody> commands(@PathVariable String runtimeId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(CLIENT_HEADER) UUID client,
            @RequestHeader(value = SESSION_HEADER, required = false) UUID session, HttpServletResponse response) {
        try {
            var subscription = service.subscribeCodex(runtimeId, authorization, client, session, false);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.TEXT_EVENT_STREAM)
                    .header(SESSION_HEADER, subscription.session().toString()).body(output -> {
                        try {
                            output.write(": connected\n\n".getBytes(StandardCharsets.UTF_8));
                            response.flushBuffer();
                            long cursor = subscription.cursor();
                            while (channel.current(subscription)) {
                                var command = channel.next(subscription, cursor);
                                if (!channel.current(subscription)) return;
                                String event = command == null ? ": keep-alive\n\n"
                                        : "id: " + command.sequence() + "\ndata: " + json.writeValueAsString(command.packet()) + "\n\n";
                                output.write(event.getBytes(StandardCharsets.UTF_8));
                                response.flushBuffer();
                                if (command != null) cursor = command.sequence();
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        } catch (IOException disconnected) {
                            // The next subscription replays retained commands.
                        }
                    });
        } catch (IOException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Codex 连接已失效或已被占用");
        }
    }

    @PostMapping(value = EVENTS, consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE) @RawResponse
    @Field(param = "runtimeId", style = "applicationIdStyle")
    ResponseEntity<Long> events(@PathVariable String runtimeId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletRequest request) throws IOException {
        authorize(runtimeId, authorization);
        byte[] body = request.getInputStream().readNBytes(MAX_EXCHANGE + 1);
        if (body.length > MAX_EXCHANGE) throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        try {
            var input = json.readValue(body, RemoteCodexChannel.Batch.class);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(channel.receive(input));
        } catch (tools.jackson.core.JacksonException | IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Codex 运行时消息无效");
        } catch (IOException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Codex 连接已失效或已被占用");
        }
    }

    private void authorize(String runtimeId, String authorization) {
        if (!channel.accepts(service.executionTenant(runtimeId, authorization), runtimeId))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "运行时未绑定 Codex 执行");
    }

}

@Configuration(proxyBeanMethods = false)
class RuntimeCheckInSecurity {
    @Bean
    @Order(1)
    SecurityFilterChain runtimeCheckInSecurityFilterChain(HttpSecurity http) throws Exception {
        return http.securityMatcher(RuntimeCheckInController.CHECK_IN, RuntimeCheckInController.APP_SERVER_FORWARD,
                        RuntimeCodexController.COMMANDS, RuntimeCodexController.EVENTS)
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.POST, RuntimeCheckInController.CHECK_IN, RuntimeCodexController.EVENTS).permitAll()
                        .requestMatchers(HttpMethod.PUT, RuntimeCheckInController.APP_SERVER_FORWARD).permitAll()
                        .requestMatchers(HttpMethod.GET, RuntimeCodexController.COMMANDS).permitAll()
                        .anyRequest().denyAll())
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .build();
    }
}
