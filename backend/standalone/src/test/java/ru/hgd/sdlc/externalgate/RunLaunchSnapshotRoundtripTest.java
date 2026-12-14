package ru.hgd.sdlc.externalgate;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunLaunchSnapshot;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Roundtrip launch_params_json: выбор адаптеров переживает запись/чтение снапшота. */
class RunLaunchSnapshotRoundtripTest {

    @Test
    void externalGateBindingsSurviveJsonRoundtrip() {
        JsonPayloads payloads = new JsonPayloads(new ObjectMapper());
        RunLaunchSnapshot snapshot = new RunLaunchSnapshot(
                "task", "isolated", "local", "require_all_gates", true,
                Map.of(), java.util.List.of(), java.util.List.of(), null, Map.of(), Map.of(),
                "model-x",
                ru.hgd.sdlc.application.execution.support.HumanApprovalContract.VERSION,
                Map.of("e2e-gate", "jenkins@trio-2"));

        String json = payloads.toJson(snapshot);
        RunLaunchSnapshot parsed = payloads.parse(json, RunLaunchSnapshot.class);

        assertThat(parsed.externalGateBindings())
                .containsExactlyEntriesOf(Map.of("e2e-gate", "jenkins@trio-2"));
        assertThat(parsed.featureRequest()).isEqualTo("task");
        assertThat(parsed.runModel()).isEqualTo("model-x");
    }
}
