package ru.hgd.sdlc.worker.application.command;

import java.util.UUID;
import ru.hgd.sdlc.worker.domain.LabRunEntity.Flow;
import ru.hgd.sdlc.worker.domain.LabRunEntity.SessionMode;

public record CreateRunCommand(UUID projectId, String feature, SessionMode sessionMode, Flow flow) {}
