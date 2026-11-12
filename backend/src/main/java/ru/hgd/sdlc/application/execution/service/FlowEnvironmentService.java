package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Launch inputs are declared by the flow, never inferred from template references. */
@Component
public class FlowEnvironmentService {
    public Set<String> collectRequiredEnvVars(FlowModel flow) {
        Set<String> keys = new LinkedHashSet<>();
        if (flow != null && flow.getEnvFields() != null) {
            flow.getEnvFields().forEach(field -> keys.add(field.key()));
        }
        return keys;
    }

    public <T> Map<String, T> declaredValues(FlowModel flow, Map<String, T> supplied) {
        Map<String, T> values = new LinkedHashMap<>();
        if (supplied != null) {
            for (String key : collectRequiredEnvVars(flow)) {
                T value = supplied.get(key);
                if (value != null && !(value instanceof String text && text.isBlank())) {
                    values.put(key, value);
                }
            }
        }
        return values;
    }
}
