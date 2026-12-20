package com.abluepoint.summer.sample.development;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/** Internal port for running a development task through an agent runtime. */
public interface AgentRuntime {
    Provider provider();

    /** Registers one execution and returns its terminal result asynchronously. */
    CompletionStage<RunResult> execute(RunRequest request, Consumer<RunEvent> onEvent);

    /** Requests interruption. The execution stage reports the outcome. */
    CompletionStage<ControlReceipt> interrupt(UUID runId);

    /** Answers one pending interaction in the specified execution. */
    CompletionStage<ControlReceipt> respond(UUID runId, UUID interactionId, Reply reply);

    enum Provider { CODEX_APP_SERVER, CLAUDE_AGENT_SDK }

    record ModelOption(String model, String displayName, List<String> efforts, String defaultEffort, boolean supportsFast) {
        ModelOption(String model, String displayName, List<String> efforts, String defaultEffort) {
            this(model, displayName, efforts, defaultEffort, false);
        }
    }
    record ModelCatalog(List<ModelOption> options, String defaultModel, String defaultEffort) {
        static final ModelCatalog EMPTY = new ModelCatalog(List.of(), null, null);
    }

    default ModelCatalog models() { return ModelCatalog.EMPTY; }

    record SessionRef(Provider provider, String id) {}

    record SourceTurn(SessionRef session, String turnId, UUID runtimeId) {
        SourceTurn(SessionRef session, String turnId) { this(session, turnId, null); }
    }

    default Optional<String> suggestNextMessage(SourceTurn source) { return Optional.empty(); }

    enum PermissionPolicy { ASK, AUTO_REVIEW, FULL_ACCESS }

    record RunRequest(UUID runId, Path workingDirectory, String profileId, String prompt,
                      Optional<SessionRef> resumeSession, Duration startupTimeout, String model, String effort,
                      List<Path> images, PermissionPolicy permissionPolicy, String serviceTier) {
        public RunRequest {
            java.util.Objects.requireNonNull(permissionPolicy);
            images = List.copyOf(images);
        }
        public RunRequest(UUID runId, Path workingDirectory, String profileId, String prompt,
                          Optional<SessionRef> resumeSession, Duration startupTimeout, String model, String effort,
                          List<Path> images, PermissionPolicy permissionPolicy) {
            this(runId, workingDirectory, profileId, prompt, resumeSession, startupTimeout, model, effort, images, permissionPolicy, null);
        }
        public RunRequest(UUID runId, Path workingDirectory, String profileId, String prompt,
                          Optional<SessionRef> resumeSession, Duration startupTimeout, String model, String effort, List<Path> images) {
            this(runId, workingDirectory, profileId, prompt, resumeSession, startupTimeout, model, effort, images, PermissionPolicy.ASK);
        }
        public RunRequest(UUID runId, Path workingDirectory, String profileId, String prompt,
                          Optional<SessionRef> resumeSession, Duration startupTimeout, String model, String effort) {
            this(runId, workingDirectory, profileId, prompt, resumeSession, startupTimeout, model, effort, List.of());
        }
        public RunRequest(UUID runId, Path workingDirectory, String profileId, String prompt,
                          Optional<SessionRef> resumeSession, Duration startupTimeout) {
            this(runId, workingDirectory, profileId, prompt, resumeSession, startupTimeout, null, null);
        }
    }

    record RunEvent(long sequence, Instant occurredAt, Event payload) {}

    sealed interface Event permits SessionBound, TextDelta, StepChanged,
            InteractionRequested, InteractionClosed, ContextUsage {}

    record ContextUsage(long usedTokens, long windowTokens) implements Event {}

    record SessionBound(SessionRef session) implements Event {}

    record TextDelta(String messageId, String text) implements Event {}

    record StepChanged(String stepId, String kind, String label, StepState state) implements Event {}

    enum StepState { RUNNING, SUCCEEDED, FAILED, DENIED }

    record InteractionRequested(UUID interactionId, Instant expiresAt,
                                Interaction interaction) implements Event {}

    record InteractionClosed(UUID interactionId, InteractionEnd reason) implements Event {}

    enum InteractionEnd { ANSWERED, EXPIRED, WITHDRAWN }

    sealed interface Interaction permits ApprovalRequest, Questions {}

    record ApprovalRequest(String action, String summary) implements Interaction {}

    record Questions(List<Question> questions) implements Interaction {
        public Questions {
            questions = List.copyOf(questions);
        }
    }

    record Question(String id, String prompt, List<Option> options,
                    boolean multipleSelections, boolean freeTextAllowed) {
        public Question {
            options = List.copyOf(options);
        }
    }

    record Option(String id, String label, String description) {}

    sealed interface Reply permits ApprovalDecision, Answers {}

    enum ApprovalDecision implements Reply { APPROVE_ONCE, DENY }

    record Answers(Map<String, Answer> byQuestionId) implements Reply {
        public Answers {
            byQuestionId = Map.copyOf(byQuestionId);
        }
    }

    record Answer(List<String> optionIds, Optional<String> freeText) {
        public Answer {
            optionIds = List.copyOf(optionIds);
        }
    }

    enum ControlReceipt {
        ACCEPTED, ALREADY_APPLIED, INACTIVE, EXPIRED, INVALID_RESPONSE, CONFLICT, DELIVERY_UNKNOWN
    }

    record RunResult(RunStatus status, Optional<String> finalText, Optional<Failure> failure, String sourceTurnId) {
        public RunResult(RunStatus status, Optional<String> finalText, Optional<Failure> failure) {
            this(status, finalText, failure, null);
        }
    }

    enum RunStatus { SUCCEEDED, FAILED, INTERRUPTED, TIMED_OUT, UNKNOWN }

    record Failure(FailureCode code, String message) {}

    enum FailureCode {
        START_FAILED, SESSION_UNAVAILABLE, SESSION_BUSY, THREAD_OPEN_REJECTED, AUTHENTICATION_FAILED, RUNTIME_ERROR,
        PROTOCOL_ERROR, CONNECTION_LOST, EVENT_DELIVERY_FAILED, IMAGE_UPLOAD_FAILED
    }
}
