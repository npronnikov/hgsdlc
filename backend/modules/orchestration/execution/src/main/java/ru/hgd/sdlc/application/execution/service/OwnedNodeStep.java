package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

/** Queued ownership fence, saved Run and Node, and the proposed new attempt. */
public record OwnedNodeStep(RunWork queued, RunEntity run, NodeModel node, NodeExecutionEntity attempt) {
}
