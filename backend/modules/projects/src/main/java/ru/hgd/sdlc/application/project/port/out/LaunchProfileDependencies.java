package ru.hgd.sdlc.application.project.port.out;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Catalog and Integration projections needed when reading or validating project launch profiles. */
public interface LaunchProfileDependencies {
    enum FlowAvailability { OK, MISSING, UNPUBLISHED, RETIRED }

    record AdapterView(String id, UUID projectId, String displayName, boolean active) {}

    FlowAvailability flowAvailability(String canonicalName);

    Optional<AdapterView> findAdapter(String adapterId);

    BindingCheck requireProductOwnerFlow(String canonicalName);

    String normalizePublishMode(String value);

    String normalizeGateMode(String value);

    @FunctionalInterface
    interface BindingCheck {
        void validateBindings(UUID projectId, Map<String, String> bindings);
    }
}
