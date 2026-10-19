import type { InputGatePermissions } from '../model/types';

export function inputPermissionsFixture(overrides: Partial<InputGatePermissions> = {}): InputGatePermissions {
  return { gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_input', phase: 'awaiting_input', gate_version: 3,
    permissions: { can_view_code: true, can_submit: true, can_rework: true }, ...overrides };
}
