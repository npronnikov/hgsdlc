package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.command.UserFilePayload;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository.LaunchInput;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunUserFilePreparationTest {
    private final RunUserFilePreparation preparation = new RunUserFilePreparation();

    @Test
    void preparesUploadsAndDurableInputsInTheSameOrder() {
        byte[] raw = "\uFEFFfirst\r\n".getBytes(StandardCharsets.UTF_8);
        var files = preparation.prepareUserFiles(List.of(
                payload("cafe\u0301.md", raw), payload("second.txt", raw)));
        var inputs = preparation.prepareRunInputs(List.of(
                new LaunchInput(0, files.get(0).name(), files.get(0).originalBytes()),
                new LaunchInput(1, files.get(1).name(), files.get(1).originalBytes())));

        for (var prepared : List.of(files, inputs)) {
            assertThat(prepared).extracting(RunUserFilePreparation.PreparedUserFile::name)
                    .containsExactly("café.md", "second.txt");
            var first = prepared.getFirst();
            var entry = first.entries().getFirst();
            first.originalBytes()[0] = 0;
            entry.bytes()[0] = 0;
            assertThat(first.originalBytes()).isEqualTo(raw);
            assertThat(entry.storedName()).isEqualTo("café.md");
            assertThat(entry.bytes()).isEqualTo("first\n".getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void rejectsGapsInDurableInputNumbering() {
        assertThatThrownBy(() -> preparation.prepareRunInputs(List.of(new LaunchInput(1, "notes.txt", new byte[0]))))
                .isInstanceOf(ValidationException.class)
                .hasMessage("Run attachment numbering is incomplete");
    }

    private static UserFilePayload payload(String name, byte[] raw) {
        return new UserFilePayload(name, Base64.getEncoder().encodeToString(raw));
    }
}
