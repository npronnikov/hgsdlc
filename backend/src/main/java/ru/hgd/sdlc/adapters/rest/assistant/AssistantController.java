package ru.hgd.sdlc.adapters.rest.assistant;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;

/**
 * Stateless stub backend for the floating AI-assistant chat window.
 *
 * No real agent, no persistence, no entities, no migrations.
 * Returns canned replies so the frontend can build/preview the UX.
 * Any {@link ru.hgd.sdlc.domain.shared.ValidationException} thrown here is
 * mapped to HTTP 400 by the existing {@code GlobalExceptionHandler}.
 */
@RestController
@RequestMapping("/api/assistant")
public class AssistantController {

    private static final List<String> CANNED_REPLIES = List.of(
            "Это заглушка. Я пока не подключён к реальному агенту, но окно чата уже работает.",
            "Понял ваш запрос. Когда бэкенд будет готов, здесь появится настоящий ответ агента.",
            "Echo-stub: сообщение получено. Используйте эту панель для будущих AI-функций.",
            "Здесь будет ответ кодинг-агента. Сейчас это демонстрационная заглушка."
    );

    private int counter = 0;

    @PostMapping("/chat")
    public ChatResponse chat(@RequestBody ChatRequest request) {
        if (request == null || request.message() == null || request.message().isBlank()) {
            throw new ValidationException("message is required");
        }
        String reply = CANNED_REPLIES.get((counter++ % CANNED_REPLIES.size()));
        return new ChatResponse(reply, java.time.Instant.now().toString());
    }

    // ---- Request / Response records (inline, per project convention) ----

    public record ChatRequest(
            @JsonProperty("message") String message
    ) {}

    public record ChatResponse(
            @JsonProperty("reply") String reply,
            @JsonProperty("created_at") String createdAt
    ) {}
}
