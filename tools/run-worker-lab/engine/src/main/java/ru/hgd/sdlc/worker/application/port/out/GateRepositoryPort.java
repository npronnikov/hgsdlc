package ru.hgd.sdlc.worker.application.port.out;

import java.util.List;
import java.util.UUID;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Decision;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Gate;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Kind;

public interface GateRepositoryPort {
    record Input(byte[] bytes, String digest) {}

    record Message(UUID id, String actor, String body) {}

    Gate get(UUID id);

    Gate lock(UUID id);

    List<Gate> list(UUID runId);

    void open(UUID id, UUID run, UUID execution, Kind kind, String prompt);

    void storeInput(UUID id, byte[] bytes, String digest);

    void accept(UUID id, Decision decision);

    void recordArtifact(UUID id, String path, String digest);

    void markApplied(UUID id);

    void close(UUID id, String status);

    long messageCount(UUID id);

    void addMessage(UUID gate, UUID id, String actor, String body);

    Input input(UUID gateId);

    List<Message> messages(UUID gateId);
}
