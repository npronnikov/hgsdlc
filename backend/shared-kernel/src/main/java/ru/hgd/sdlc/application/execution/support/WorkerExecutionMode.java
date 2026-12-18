package ru.hgd.sdlc.application.execution.support;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.util.Locale;

public enum WorkerExecutionMode {
    LEGACY, FOUNDATION, V2;

    private static final String MODE_EXPRESSION =
            "#{T(ru.hgd.sdlc.application.execution.support.WorkerExecutionMode).from(environment)";
    public static final String MANAGED_EXPRESSION = MODE_EXPRESSION + ".managed()}";
    public static final String V2_EXPRESSION = MODE_EXPRESSION + ".schemaV2()}";

    // Historical integration fixtures exercise the earlier contracts. Their marker exists only
    // on the test classpath, so deployments cannot select those modes through configuration.
    private static final boolean FIXTURES_AVAILABLE = WorkerExecutionMode.class.getClassLoader()
            .getResource("worker-execution-test-fixtures") != null;

    public static WorkerExecutionMode from(Environment environment) {
        if (!FIXTURES_AVAILABLE) {
            return V2;
        }
        return valueOf(environment.getProperty("hgsdlc.test.worker-fixture", "v2").toUpperCase(Locale.ROOT));
    }

    public boolean managed() {
        return this != LEGACY;
    }

    public boolean schemaV2() {
        return this == V2;
    }

    public static final class Managed implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return from(context.getEnvironment()).managed();
        }
    }

    public static final class V2Schema implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return from(context.getEnvironment()).schemaV2();
        }
    }

    public static final class PreviousSchema implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return !from(context.getEnvironment()).schemaV2();
        }
    }
}
