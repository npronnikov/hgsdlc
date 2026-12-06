package ru.hgd.sdlc.adapters.rest.repochat;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.repochat.port.out.RepoChatAgentPort;
import ru.hgd.sdlc.application.repochat.service.RepoChatChange;
import ru.hgd.sdlc.application.repochat.service.RepoChatLiveTurn;
import ru.hgd.sdlc.application.repochat.service.RepoChatTurnEvent;
import ru.hgd.sdlc.application.repochat.service.RepoChatService;
import ru.hgd.sdlc.application.repochat.service.RepoChatTurnService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.repochat.RepoChatEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatMessageEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatMode;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Files;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Чат по репозиторию: агент в песочнице AI-ноды над рабочей копией, изменения и патч. */
@Slf4j
@RestController
@RequestMapping("/api/repo-chats")
@RequiredArgsConstructor
public class RepoChatController {
    static final String NO_ACTIVE_TURN = "no_active_turn";

    private final RepoChatService chatService;
    private final RepoChatTurnService turnService;
    private final RepoChatAgentPort agentPort;
    private final ObjectMapper objectMapper;
    private final RepoChatStreamPump streamPump;

    @PostMapping
    public RepoChatResponse create(@RequestBody CreateRepoChatRequest request, Authentication authentication) {
        if (request == null) {
            throw new ValidationException("request body is required");
        }
        SendMessageRequest initial = request.initialMessage();
        if (initial != null && initial.message() == null) throw new ValidationException("message is required");
        RepoChatEntity chat = turnService.createChat(user(authentication), parseUuid(request.projectId(), "project_id"),
                request.repositoryAlias(), request.baseBranch(), request.title(),
                initial == null ? null : initial.message(), parseMode(initial == null ? null : initial.mode()),
                initial == null ? null : initial.model());
        return RepoChatResponse.from(chat, turnService.isTurnActive(chat.getId()), false);
    }

    @GetMapping
    public List<RepoChatResponse> list(Authentication authentication) {
        return chatService.list(user(authentication)).stream()
                .map(chat -> RepoChatResponse.from(chat, turnService.isTurnActive(chat.getId()),
                        turnService.isAwaitingAnswer(chat.getId()))).toList();
    }

    @GetMapping("/branches")
    public BranchesResponse branches(
            @RequestParam("project_id") String projectId,
            @RequestParam(value = "repository_alias", required = false) String repositoryAlias,
            Authentication authentication) {
        var remote = chatService.listBranches(user(authentication), parseUuid(projectId, "project_id"), repositoryAlias);
        return new BranchesResponse(remote.defaultBranch(), remote.branches());
    }

    /** Id чатов, в сообщениях которых есть строка {@code q}. */
    @GetMapping("/search")
    public List<UUID> search(@RequestParam("q") String query, Authentication authentication) {
        return chatService.searchChats(user(authentication), query).stream().map(RepoChatEntity::getId).toList();
    }

    @GetMapping(value = "/search", params = "details=true")
    public List<RepoChatResponse> searchDetails(@RequestParam("q") String query, Authentication authentication) {
        return chatService.searchChats(user(authentication), query).stream()
                .map(chat -> RepoChatResponse.from(chat, turnService.isTurnActive(chat.getId()),
                        turnService.isAwaitingAnswer(chat.getId()))).toList();
    }

    @GetMapping("/models")
    public ModelsResponse models() {
        AssistantChatModels catalog = agentPort.modelCatalog();
        return new ModelsResponse(
                catalog.availableModels().stream().map(m -> new ModelResponse(m.modelId(), m.name(), m.description())).toList(),
                catalog.currentModelId());
    }

    @GetMapping("/{id}")
    public RepoChatResponse get(@PathVariable UUID id, Authentication authentication) {
        return RepoChatResponse.from(chatService.get(user(authentication), id), turnService.isTurnActive(id),
                turnService.isAwaitingAnswer(id));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id, Authentication authentication) {
        turnService.deleteChat(user(authentication), id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/messages")
    public List<MessageResponse> messages(@PathVariable UUID id, Authentication authentication) {
        return chatService.messages(user(authentication), id).stream().map(MessageResponse::from).toList();
    }

    /**
     * Запускает ход и стримит его события. Ход не зависит от соединения: при отключении клиента
     * агент продолжает работу, к ходу можно подключиться снова через {@code /turn/attach}.
     */
    @PostMapping(value = "/{id}/messages/stream", produces = "application/x-ndjson")
    public ResponseEntity<ResponseBodyEmitter> stream(
            @PathVariable UUID id,
            @RequestBody SendMessageRequest request,
            Authentication authentication
    ) {
        User user = user(authentication);
        // владелец, готовность, текст и занятость проверяются до 200: ошибки уходят HTTP-кодами
        return ndjson(streamPump.stream(() -> turnService.startTurn(user, id,
                request == null ? null : request.message(),
                parseMode(request == null ? null : request.mode()),
                request == null ? null : request.model())));
    }

    /** Повторное подключение к идущему ходу: накопленные события, затем живые. */
    @PostMapping(value = "/{id}/turn/attach", produces = "application/x-ndjson")
    public ResponseEntity<ResponseBodyEmitter> attach(@PathVariable UUID id, Authentication authentication) throws IOException {
        RepoChatLiveTurn turn = turnService.activeTurn(user(authentication), id).orElse(null);
        if (turn == null) {
            ResponseBodyEmitter emitter = new ResponseBodyEmitter();
            new RepoChatNdjsonSink(emitter, objectMapper).send(RepoChatTurnEvent.done(NO_ACTIVE_TURN));
            emitter.complete();
            return ndjson(emitter);
        }
        return ndjson(streamPump.stream(() -> turn));
    }

    private static ResponseEntity<ResponseBodyEmitter> ndjson(ResponseBodyEmitter emitter) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_NDJSON).body(emitter);
    }

    /** Ответ на вопрос агента; {@code skip: true} — пропустить, агент продолжит без ответа. */
    @PostMapping("/{id}/questions/{questionId}/answer")
    public ResponseEntity<Void> answer(
            @PathVariable UUID id,
            @PathVariable String questionId,
            @RequestBody AnswerQuestionRequest request,
            Authentication authentication
    ) {
        boolean skip = request != null && Boolean.TRUE.equals(request.skip());
        java.util.Map<String, String> answers = request == null ? null : request.answers();
        if (!skip && (answers == null || answers.isEmpty())) {
            throw new ValidationException("answers are required");
        }
        turnService.answerQuestion(user(authentication), id, questionId, skip ? null : answers);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<Void> cancel(@PathVariable UUID id, Authentication authentication) {
        turnService.cancel(user(authentication), id);
        return ResponseEntity.accepted().build();
    }

    @GetMapping("/{id}/changes")
    public List<ChangeResponse> changes(@PathVariable UUID id, Authentication authentication) {
        return chatService.changes(user(authentication), id).stream().map(ChangeResponse::from).toList();
    }

    @GetMapping("/{id}/diff")
    public DiffResponse diff(
            @PathVariable UUID id,
            @RequestParam("path") String path,
            Authentication authentication
    ) {
        return new DiffResponse(path, chatService.fileDiff(user(authentication), id, path));
    }

    @GetMapping("/{id}/patch")
    public void patch(@PathVariable UUID id, Authentication authentication, HttpServletResponse response) throws IOException {
        RepoChatService.Patch patch = chatService.patch(user(authentication), id);
        try {
            response.setContentType("text/x-diff;charset=UTF-8");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment().filename(patch.fileName()).build().toString());
            Files.copy(patch.content(), response.getOutputStream());
        } finally {
            Files.deleteIfExists(patch.content());
        }
    }

    private static User user(Authentication authentication) {
        return (User) authentication.getPrincipal();
    }

    private static UUID parseUuid(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new ValidationException(field + " is required");
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Invalid " + field + ": " + value);
        }
    }

    static RepoChatMode parseMode(String value) {
        if (value == null || value.isBlank()) {
            return RepoChatMode.PLAN;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "plan" -> RepoChatMode.PLAN;
            case "edit" -> RepoChatMode.EDIT;
            default -> throw new ValidationException("Unsupported mode: " + value);
        };
    }

    public record CreateRepoChatRequest(
            @JsonProperty("project_id") String projectId,
            @JsonProperty("repository_alias") String repositoryAlias,
            @JsonProperty("base_branch") String baseBranch,
            @JsonProperty("title") String title,
            @JsonProperty("initial_message") SendMessageRequest initialMessage
    ) {}

    public record AnswerQuestionRequest(
            @JsonProperty("answers") java.util.Map<String, String> answers,
            @JsonProperty("skip") Boolean skip
    ) {}

    public record SendMessageRequest(
            @JsonProperty("message") String message,
            @JsonProperty("mode") String mode,
            @JsonProperty("model") String model
    ) {}

    public record RepoChatResponse(
            @JsonProperty("id") String id,
            @JsonProperty("project_id") String projectId,
            @JsonProperty("repository_alias") String repositoryAlias,
            @JsonProperty("base_branch") String baseBranch,
            @JsonProperty("base_head_sha") String baseHeadSha,
            @JsonProperty("status") String status,
            @JsonProperty("error_message") String errorMessage,
            @JsonProperty("title") String title,
            @JsonProperty("created_at") String createdAt,
            @JsonProperty("updated_at") String updatedAt,
            @JsonProperty("turn_active") boolean turnActive,
            @JsonProperty("awaiting_answer") boolean awaitingAnswer
    ) {
        static RepoChatResponse from(RepoChatEntity chat, boolean turnActive, boolean awaitingAnswer) {
            return new RepoChatResponse(
                    chat.getId().toString(),
                    chat.getProjectId().toString(),
                    chat.getRepositoryAlias(),
                    chat.getBaseBranch(),
                    chat.getBaseHeadSha(),
                    chat.getStatus().name().toLowerCase(Locale.ROOT),
                    chat.getErrorMessage(),
                    chat.getTitle(),
                    chat.getCreatedAt() == null ? null : chat.getCreatedAt().toString(),
                    chat.getUpdatedAt() == null ? null : chat.getUpdatedAt().toString(),
                    turnActive,
                    awaitingAnswer);
        }
    }

    public record MessageResponse(
            @JsonProperty("id") String id,
            @JsonProperty("role") String role,
            @JsonProperty("mode") String mode,
            @JsonProperty("content") String content,
            @JsonProperty("error") boolean error,
            @JsonProperty("created_at") String createdAt
    ) {
        static MessageResponse from(RepoChatMessageEntity message) {
            return new MessageResponse(
                    message.getId().toString(),
                    message.getRole().name().toLowerCase(Locale.ROOT),
                    message.getMode() == null ? null : message.getMode().name().toLowerCase(Locale.ROOT),
                    message.getContent(),
                    message.isErrorFlag(),
                    message.getCreatedAt() == null ? null : message.getCreatedAt().toString());
        }
    }

    public record ChangeResponse(
            @JsonProperty("path") String path,
            @JsonProperty("old_path") String oldPath,
            @JsonProperty("status") String status,
            @JsonProperty("additions") Integer additions,
            @JsonProperty("deletions") Integer deletions
    ) {
        static ChangeResponse from(RepoChatChange change) {
            return new ChangeResponse(change.path(), change.oldPath(), change.status(),
                    change.additions(), change.deletions());
        }
    }

    public record BranchesResponse(
            @JsonProperty("default_branch") String defaultBranch,
            @JsonProperty("branches") List<String> branches) {}

    public record DiffResponse(@JsonProperty("path") String path, @JsonProperty("diff") String diff) {}

    public record ModelsResponse(
            @JsonProperty("models") List<ModelResponse> models,
            @JsonProperty("current_model_id") String currentModelId
    ) {}

    public record ModelResponse(
            @JsonProperty("model_id") String modelId,
            @JsonProperty("name") String name,
            @JsonProperty("description") String description
    ) {}
}
