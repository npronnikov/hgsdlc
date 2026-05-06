package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.port.in.ExecutionAuditUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionFindUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionListUseCase;

public interface ExecutionQueryUseCase extends ExecutionFindUseCase, ExecutionListUseCase, ExecutionAuditUseCase {
}
