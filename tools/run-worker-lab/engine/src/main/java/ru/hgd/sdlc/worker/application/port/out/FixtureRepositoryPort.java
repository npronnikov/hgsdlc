package ru.hgd.sdlc.worker.application.port.out;

import java.nio.file.Path;
import java.util.List;

public interface FixtureRepositoryPort {
    List<String> aliases();

    Path origin(String alias);
}
