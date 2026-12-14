package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.List;
import java.util.UUID;

public interface OwnedRunCreationRepository {
    void insertRun(RunEntity run, String workerId);

    void insertLaunchFile(UUID runId, int ordinal, String name, byte[] originalBytes);

    List<LaunchInput> findLaunchInputs(UUID runId);

    record LaunchInput(int ordinal, String name, byte[] content) {
        public LaunchInput {
            content = content.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }
}
