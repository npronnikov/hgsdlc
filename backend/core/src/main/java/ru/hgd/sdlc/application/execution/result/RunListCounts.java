package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.Map;

public record RunListCounts(long total, Map<RunStatus, Long> byStatus) {}
