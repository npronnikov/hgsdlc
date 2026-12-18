package ru.hgd.sdlc.application.serverstate.port.out;

import java.util.Optional;

public interface ExecutionSettingsRevisionQuery {
    Optional<Long> find();
}
