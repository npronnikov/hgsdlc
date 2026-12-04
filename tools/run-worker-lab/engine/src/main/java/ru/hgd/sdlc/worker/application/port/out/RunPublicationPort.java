package ru.hgd.sdlc.worker.application.port.out;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

public interface RunPublicationPort {
    String prepareCommit(Path repository, UUID runId) throws IOException, InterruptedException;

    String readRemote(Path repository, Path origin, String ref) throws IOException, InterruptedException;

    void requireAncestor(Path repository, String previous, String wanted) throws IOException, InterruptedException;

    void pushFixture(Path repository, Path origin, String ref, String expected, String target)
            throws IOException, InterruptedException;
}
