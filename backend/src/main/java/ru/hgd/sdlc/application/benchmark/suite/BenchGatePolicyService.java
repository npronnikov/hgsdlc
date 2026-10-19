package ru.hgd.sdlc.application.benchmark.suite;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.benchmark.BenchGatesMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * Ран → клетка → сьют → gates. При MANUAL гейт живёт в инбоксе и ждёт решения человека;
 * раны вне клеток (судья, smoke) ручных решений не получают. Авто-аппрув диспетчера идёт
 * от суррогатного системного актора {@link #SYSTEM_USERNAME} (фиксированный id, без строки
 * в users; логин/создание такого имени запрещены в AuthService/UserManagementService).
 */
@Service
public class BenchGatePolicyService {

    public static final String SYSTEM_USERNAME = "benchmark-system";
    public static final UUID SYSTEM_USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final BenchSuiteRepository suiteRepository;

    public BenchGatePolicyService(BenchSuiteRepository suiteRepository) {
        this.suiteRepository = suiteRepository;
    }

    /** Суррогатный актор авто-аппрува: живёт только в памяти диспетчера. */
    public static User benchmarkSystemUser() {
        return User.builder()
                .id(SYSTEM_USER_ID)
                .username(SYSTEM_USERNAME)
                .displayName("Benchmark System")
                .role(Role.ADMIN)
                .roles(Set.of(Role.ADMIN))
                .passwordHash("")
                .enabled(true)
                .createdAt(Instant.EPOCH)
                .build();
    }

    public boolean isSystemDecision(RunEntity run, User actor) {
        return run != null && run.getLaunchSource() == RunLaunchSource.BENCHMARK
                && actor != null && actor.isEnabled() && SYSTEM_USER_ID.equals(actor.getId())
                && SYSTEM_USERNAME.equals(actor.getUsername());
    }

    public boolean isManualAllowed(UUID runId) {
        return suiteRepository.findCellByRunId(runId)
                .flatMap(cell -> suiteRepository.findSuiteById(cell.getSuiteId()))
                .filter(suite -> suite.getGates() == BenchGatesMode.MANUAL)
                .isPresent();
    }

    /**
     * Любое ручное решение по гейту BENCHMARK-рана (аппрув, ввод, takeover) — только при
     * gates=MANUAL; иначе решает диспетчер. Единая точка для GateDecisionService и takeover.
     */
    public void enforceHumanDecisionAllowed(RunEntity run, User actor) {
        if (run == null || run.getLaunchSource() != RunLaunchSource.BENCHMARK) {
            return;
        }
        // доверяем суррогатному актору диспетчера (фиксированный id), а не имени:
        // реальный аккаунт с логином benchmark-system системой не является
        if (isSystemDecision(run, actor)) {
            return;
        }
        if (actor != null && isManualAllowed(run.getId())) {
            return;
        }
        throw new ForbiddenException("bench gate decisions are resolved by the experiment gates policy");
    }
}
