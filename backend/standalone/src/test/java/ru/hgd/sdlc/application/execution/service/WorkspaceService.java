package ru.hgd.sdlc.application.execution.service;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import org.springframework.stereotype.Service;

@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Service
public class WorkspaceService {
}
