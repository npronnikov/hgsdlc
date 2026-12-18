package ru.hgd.sdlc.application.project.port.in;

import ru.hgd.sdlc.domain.project.Project;

import java.util.Optional;
import java.util.UUID;

/** A transaction that coordinates project archival with run/benchmark/schedule acceptance. */
public interface ProjectTransactionQueries extends ProjectQueries {
    Optional<Project> lockById(UUID projectId);
}
