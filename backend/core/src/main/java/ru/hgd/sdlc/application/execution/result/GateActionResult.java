package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

public record GateActionResult(
        GateInstanceEntity gate,
        RunEntity run
) {}

