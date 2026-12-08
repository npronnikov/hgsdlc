package ru.hgd.sdlc.application.execution;

import java.util.UUID;

/** Positions a worker task at a specific durable version of its assigned Run. */
public record RunWork(UUID runId, String workerId, UUID incarnationId, long resourceVersion,
                      String nodeId, UUID attemptId) {}
