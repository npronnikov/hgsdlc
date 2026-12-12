package ru.hgd.sdlc.runtime;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.service.NodeExecutionRouter;
import ru.hgd.sdlc.application.execution.port.out.NodeExecutorPort;
import ru.hgd.sdlc.application.execution.service.LegacyRunStepService;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

class NodeExecutionRouterTest {

    @Test
    void dispatchesToMatchingExecutor() {
        AtomicBoolean called = new AtomicBoolean(false);
        NodeExecutorPort aiExecutor = new NodeExecutorPort() {
            @Override
            public String nodeKind() {
                return "ai";
            }

            @Override
            public boolean execute(LegacyRunStepService stepService, RunEntity run, NodeModel node, NodeExecutionEntity execution) {
                called.set(true);
                return true;
            }
        };

        NodeExecutionRouter router = new NodeExecutionRouter(List.of(aiExecutor));
        boolean result = router.execute(
                null,
                RunEntity.builder().id(UUID.randomUUID()).build(),
                NodeModel.builder().id("n1").nodeKind("ai").build(),
                NodeExecutionEntity.builder().id(UUID.randomUUID()).build(),
                "ai"
        );

        Assertions.assertTrue(result);
        Assertions.assertTrue(called.get());
    }

    @Test
    void throwsForUnknownNodeKind() {
        NodeExecutionRouter router = new NodeExecutionRouter(List.of());

        NodeFailureException ex = Assertions.assertThrows(
                NodeFailureException.class,
                () -> router.execute(
                        null,
                        RunEntity.builder().id(UUID.randomUUID()).build(),
                        NodeModel.builder().id("n1").nodeKind("unknown").build(),
                        NodeExecutionEntity.builder().id(UUID.randomUUID()).build(),
                        "unknown"
                )
        );

        Assertions.assertEquals("UNSUPPORTED_NODE_KIND", ex.getErrorCode());
        Assertions.assertTrue(ex.getMessage().contains("Unsupported node kind"));
    }
}
