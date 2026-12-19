package ru.hgd.sdlc.application.execution.port.in;

import java.util.UUID;

/** Checks whether discovery succeeded for the current agent configuration. */
public interface CodingAgentCheckQueries {
    boolean isSuccessful(UUID checkId);
}
