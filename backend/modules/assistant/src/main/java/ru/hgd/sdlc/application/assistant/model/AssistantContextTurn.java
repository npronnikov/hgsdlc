package ru.hgd.sdlc.application.assistant.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

public record AssistantContextTurn(String prompt, String answer, String status,
                                   @JsonProperty("created_at") Instant createdAt,
                                   String model, AssistantTurnDetails details) {}
