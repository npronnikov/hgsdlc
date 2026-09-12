package ru.hgd.sdlc.application.benchmark.suite;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.TokenUsagePayload;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.time.Duration;
import java.util.List;

/**
 * Единственный строитель метрик клетки (freeze-once): токены — только информация,
 * в агрегат/оценку не входят. tokIn = Σinput + Σcache_read (кэш-чтение — входящие),
 * tokOut = Σoutput, tokCached = Σ(cached_input + cache_read); usage unknown → null (нет данных).
 */
@Component
public class BenchMetricsFreezer {

    private static final ObjectMapper JSON = new ObjectMapper();

    public record FrozenMetrics(Long tokIn, Long tokOut, Long tokCached, Long durationMs) {}

    public FrozenMetrics freeze(RunEntity run, List<NodeExecutionEntity> nodeExecutions) {
        TokenUsagePayload usage = usageOf(run, nodeExecutions);
        Long tokIn = null;
        Long tokOut = null;
        Long tokCached = null;
        if (usage != null && usage.known()) {
            tokIn = usage.inputTokens() + usage.cacheReadInputTokens();
            tokOut = usage.outputTokens();
            tokCached = usage.cachedInputTokens() + usage.cacheReadInputTokens();
        }
        return new FrozenMetrics(tokIn, tokOut, tokCached, durationMs(run));
    }

    // первично — агрегат рана (runs.token_usage_json, пересчитывается только по ai-нодам);
    // фоллбэк — сумма нод, если агрегат ещё не записан
    private TokenUsagePayload usageOf(RunEntity run, List<NodeExecutionEntity> nodeExecutions) {
        TokenUsagePayload aggregate = parse(run.getTokenUsageJson());
        if (aggregate != null) {
            return aggregate;
        }
        long input = 0;
        long output = 0;
        long cachedInput = 0;
        long cacheRead = 0;
        boolean known = false;
        for (NodeExecutionEntity execution : nodeExecutions == null ? List.<NodeExecutionEntity>of() : nodeExecutions) {
            TokenUsagePayload node = parse(execution.getTokenUsageJson());
            if (node == null || !node.known()) {
                continue;
            }
            known = true;
            input += node.inputTokens();
            output += node.outputTokens();
            cachedInput += node.cachedInputTokens();
            cacheRead += node.cacheReadInputTokens();
        }
        if (!known) {
            return null;
        }
        return new TokenUsagePayload(input, output, cachedInput, 0, cacheRead, 0,
                input + output + cachedInput + cacheRead, true, 0, 0, null);
    }

    private static TokenUsagePayload parse(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.readValue(json, TokenUsagePayload.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private static Long durationMs(RunEntity run) {
        if (run.getStartedAt() == null || run.getFinishedAt() == null) {
            return null;
        }
        return Duration.between(run.getStartedAt(), run.getFinishedAt()).toMillis();
    }
}
