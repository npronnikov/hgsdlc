package ru.hgd.sdlc.application.benchmark;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Candidate Run → frozen benchmark case → gate mode. При MANUAL гейт ждёт решения человека;
 * вне benchmark case ручные решения определяются обычной политикой Run. Авто-аппрув идёт
 * от суррогатного системного актора {@link #SYSTEM_USERNAME} (фиксированный id, без строки
 * в users; логин/создание такого имени запрещены в AuthService/UserManagementService).
 */
@Service("benchGatePolicyService")
public class BenchGatePolicyService {

    public static final String SYSTEM_USERNAME = "benchmark-system";
    public static final UUID SYSTEM_USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public BenchGatePolicyService(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Суррогатный актор авто-аппрува: живёт только в памяти диспетчера. */
    public static User benchmarkSystemUser() {
        return User.builder()
                .id(SYSTEM_USER_ID)
                .username(SYSTEM_USERNAME)
                .displayName("Benchmark System")
                .globalRole(GlobalRole.ADMIN)
                .role(Role.ADMIN)
                .roles(Set.of(Role.ADMIN))
                .passwordHash("")
                .enabled(true)
                .createdAt(Instant.EPOCH)
                .build();
    }

    public boolean isSystemDecision(RunEntity run, User actor) {
        return run != null && run.getLaunchSource() == RunLaunchSource.BENCHMARK
                && actor != null && actor.isEnabled() && isSystemIdentity(actor.getId(), actor.getUsername());
    }

    public static boolean isSystemIdentity(UUID id, String username) {
        return SYSTEM_USER_ID.equals(id) && SYSTEM_USERNAME.equals(username);
    }

    public boolean isManualAllowed(UUID runId) {
        List<String> modes = jdbc.query("SELECT br.gate_mode FROM benchmark_run_cases bc JOIN benchmark_runs br ON br.id=bc.benchmark_run_id WHERE bc.candidate_run_id=?",
                (rs, row) -> rs.getString(1), runId);
        return !modes.isEmpty() && "MANUAL".equals(modes.getFirst());
    }

    public boolean isAssistanceRequired(UUID runId) {
        List<String> statuses = jdbc.query("SELECT status FROM benchmark_run_cases WHERE candidate_run_id=?",
                (rs, row) -> rs.getString(1), runId);
        return statuses.contains("ASSISTANCE_REQUIRED");
    }

    public boolean isClarificationAllowed(RunEntity run, UUID gateId, User actor) {
        if (run.getLaunchSource() != RunLaunchSource.BENCHMARK) {
            return true;
        }
        if (actor == null || isSystemDecision(run, actor)) {
            return false;
        }
        return !jdbc.query("""
                SELECT bc.id FROM benchmark_run_cases bc
                JOIN benchmark_runs br ON br.id = bc.benchmark_run_id
                WHERE bc.candidate_run_id = ? AND br.status = 'RUNNING'
                  AND (br.gate_mode = 'MANUAL' AND bc.status = 'RUNNING'
                    OR bc.status = 'ASSISTANCE_REQUIRED' AND bc.assistance_gate_id = ?)
                """, (rs, row) -> rs.getObject(1, UUID.class), run.getId(), gateId).isEmpty();
    }

    /**
     * Approval and takeover in a benchmark candidate require MANUAL gates.
     * Assisted input has a separate, narrower rule below.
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

    /** An automatic candidate accepts a human response only at a stalled human_input gate. */
    public void enforceHumanInputAllowed(RunEntity run, User actor) {
        if (run == null || run.getLaunchSource() != RunLaunchSource.BENCHMARK
                || isSystemDecision(run, actor) || actor != null
                && (isManualAllowed(run.getId()) || isAssistanceRequired(run.getId()))) {
            return;
        }
        throw new ForbiddenException("bench human input requires assistance or manual gates");
    }
}
