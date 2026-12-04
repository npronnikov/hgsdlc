package ru.hgd.sdlc.worker.application.port.out;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.LabRunEntity.Position;

public interface AcpProcessPort {
    TurnProcess start(LabRunEntity run, UUID tick, Path workspace, boolean command) throws IOException;

    void recover() throws IOException;

    interface TurnProcess extends AutoCloseable {
        void initialize() throws IOException, InterruptedException;

        UUID createSession() throws IOException, InterruptedException;

        void loadSession(UUID session) throws IOException, InterruptedException;

        void prompt(UUID session, Position position, String context) throws IOException, InterruptedException;

        String clarification();

        int executeCommand() throws IOException, InterruptedException;

        boolean isAlive();

        @Override
        void close();
    }
}
