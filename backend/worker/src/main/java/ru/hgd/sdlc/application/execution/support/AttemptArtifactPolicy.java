package ru.hgd.sdlc.application.execution.support;

public record AttemptArtifactPolicy(
        AttemptTriggerType attemptTriggerType,
        boolean reworkKeepChanges,
        ProducedArtifactValidationMode projectProducedMode,
        ProducedArtifactValidationMode runProducedMode
) {

    public static AttemptArtifactPolicy strict(AttemptTriggerType triggerType) {
        return new AttemptArtifactPolicy(
                triggerType,
                false,
                ProducedArtifactValidationMode.STRICT_CHANGED,
                ProducedArtifactValidationMode.STRICT_CHANGED
        );
    }

    public static AttemptArtifactPolicy reworkKeep() {
        return new AttemptArtifactPolicy(
                AttemptTriggerType.REWORK_KEEP,
                true,
                ProducedArtifactValidationMode.EXISTS_ONLY_FOR_KEEP_REWORK,
                ProducedArtifactValidationMode.EXISTS_ONLY_FOR_KEEP_REWORK
        );
    }
}
