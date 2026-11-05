package ru.hgd.sdlc.application.catalog.workflow;

import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.shared.validation.CatalogStorageRules;
import ru.hgd.sdlc.application.shared.validation.StorageConstraints;
import ru.hgd.sdlc.application.shared.validation.ViolationCollector;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;

import java.util.List;

/**
 * V14 (уровень сохранения): node ID ≤ 255, ID external-gate узла ≤ 160
 * (колонка external_gates.node_id), известные на этапе сохранения логические
 * пути артефактов ≤ 2048. Проверяется нормализованная модель до записи и при
 * read-only validation, чтобы отказ не откладывался до запуска. Фактически
 * разрешённые runtime-пути с workspace/run-префиксом проверяются отдельно на
 * этапе materializer (см. ArtifactMaterializer).
 */
public final class FlowStorageBoundary {

    private FlowStorageBoundary() {
    }

    public static void validate(FlowModel model, ViolationCollector collector) {
        if (model == null || model.getNodes() == null) {
            return;
        }
        List<NodeModel> nodes = model.getNodes();
        for (int i = 0; i < nodes.size(); i++) {
            NodeModel node = nodes.get(i);
            if (node == null) {
                continue;
            }
            String nodePath = StorageConstraints.pointer("flow_yaml", "nodes", String.valueOf(i));
            boolean externalGate = NodeKind.EXTERNAL_GATE.equals(normalizeKind(node));
            int idMax = externalGate ? CatalogStorageRules.EXTERNAL_GATE_ID_MAX : CatalogStorageRules.NODE_ID_MAX;
            CatalogStorageRules.text(collector, nodePath + "/id", "id", node.getId(), idMax);

            artifactPaths(collector, nodePath + "/execution_context",
                    node.getExecutionContext() == null ? List.of()
                            : node.getExecutionContext().stream().map(ExecutionContextEntry::getPath).toList());
            artifactPaths(collector, nodePath + "/produced_artifacts",
                    node.getProducedArtifacts() == null ? List.of()
                            : node.getProducedArtifacts().stream().map(PathRequirement::getPath).toList());
            artifactPaths(collector, nodePath + "/expected_mutations",
                    node.getExpectedMutations() == null ? List.of()
                            : node.getExpectedMutations().stream().map(PathRequirement::getPath).toList());
            artifactPaths(collector, nodePath + "/review_artifacts", node.getReviewArtifacts());
            CatalogStorageRules.text(collector, nodePath + "/input_artifact", "input_artifact",
                    node.getInputArtifact(), CatalogStorageRules.ARTIFACT_PATH_MAX);
            CatalogStorageRules.text(collector, nodePath + "/output_artifact", "output_artifact",
                    node.getOutputArtifact(), CatalogStorageRules.ARTIFACT_PATH_MAX);
        }
    }

    private static void artifactPaths(ViolationCollector collector, String listPath, List<String> paths) {
        if (paths == null) {
            return;
        }
        for (int i = 0; i < paths.size(); i++) {
            String path = paths.get(i);
            if (path == null) {
                continue;
            }
            String itemPath = listPath + "/" + i + "/path";
            if (path.length() > CatalogStorageRules.ARTIFACT_PATH_MAX) {
                collector.add(ru.hgd.sdlc.domain.shared.ValidationViolation.body(
                        ru.hgd.sdlc.domain.shared.ViolationCodes.MAX_LENGTH, itemPath,
                        "artifact path must be at most " + CatalogStorageRules.ARTIFACT_PATH_MAX
                                + " " + StorageConstraints.UNIT_CHARACTERS,
                        java.util.Map.of("max", CatalogStorageRules.ARTIFACT_PATH_MAX,
                                "unit", StorageConstraints.UNIT_CHARACTERS)));
            }
        }
    }

    private static String normalizeKind(NodeModel node) {
        String kind = node.getNodeKind() != null && !node.getNodeKind().isBlank()
                ? node.getNodeKind()
                : node.getType();
        return kind == null ? "" : kind.trim().toLowerCase(java.util.Locale.ROOT).replace('-', '_').replace(' ', '_');
    }
}
