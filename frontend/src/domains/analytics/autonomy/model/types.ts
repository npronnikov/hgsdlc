/**
 * Типы для домена autonomy. Соответствие полей снимка `/analytics/projects/:id/autonomy`.
 */

/** Локальный тип — используется только внутри этого файла (AutonomySnapshot.summary);
 *  наружу не экспортируется. */
interface AutonomySummary {
  weighted_structural_autonomy_index_pct: number;
  delta_weighted_structural_autonomy_index_pp: number;
  avg_input_gate_instances_per_successful_run: number;
  delta_avg_input_gate_instances_per_successful_run: number;
  avg_approval_gate_instances_per_successful_run: number;
  delta_avg_approval_gate_instances_per_successful_run: number;
  avg_input_gate_wait_minutes_per_successful_run: number;
  delta_avg_input_gate_wait_minutes_per_successful_run: number;
  input_gate_wait_minutes_total: number;
  avg_approval_gate_wait_minutes_per_successful_run: number;
  delta_avg_approval_gate_wait_minutes_per_successful_run: number;
  approval_gate_wait_minutes_total: number;
  rework_requested_count: number;
  delta_rework_requested_count: number;
  successful_runs_current: number;
  successful_runs_previous: number;
  delta_successful_runs: number;
  successful_runs_with_gates_bypassed_current: number;
  successful_runs_with_gates_bypassed_previous: number;
  delta_successful_runs_with_gates_bypassed: number;
  [key: string]: number | string | null | undefined;
}

export interface AutonomyFlowRow {
  flow_canonical_name: string;
  row_status: string;
  successful_runs_current: number;
  successful_runs_previous: number;
  delta_successful_runs: number;
  structural: {
    nodes_avg: number;
    input_gates_avg: number;
    approval_gates_avg: number;
    autonomy_index_pct_avg: number;
    [key: string]: number | string | null | undefined;
  };
  actual: {
    avg_input_gate_instances_per_successful_run: number;
    delta_avg_input_gate_instances_per_successful_run: number;
    avg_approval_gate_instances_per_successful_run: number;
    delta_avg_approval_gate_instances_per_successful_run: number;
    [key: string]: number | string | null | undefined;
  };
  wait_time: {
    avg_input_gate_wait_minutes_per_successful_run: number;
    delta_avg_input_gate_wait_minutes_per_successful_run: number;
    input_gate_wait_minutes_total: number;
    avg_approval_gate_wait_minutes_per_successful_run: number;
    delta_avg_approval_gate_wait_minutes_per_successful_run: number;
    approval_gate_wait_minutes_total: number;
    [key: string]: number | string | null | undefined;
  };
  rework: {
    rework_requested_count: number;
    delta_rework_requested_count: number;
    [key: string]: number | string | null | undefined;
  };
  [key: string]: unknown;
}

export interface AutonomyPeriod {
  current_from?: string | null;
  current_to?: string | null;
  previous_from?: string | null;
  previous_to?: string | null;
}

export interface AutonomySnapshot {
  period?: AutonomyPeriod;
  summary?: AutonomySummary;
  flows?: AutonomyFlowRow[];
  [key: string]: unknown;
}
