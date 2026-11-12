import { describe, expect, it } from 'vitest';

import { buildEnvObject, collectDeclaredEnvKeys, envVariableHint, envVariableLabel } from './envVariables';

describe('env_fields display metadata', () => {
  const fields = [{ key: 'ticket_number', title: 'Номер тикета', hint: 'Например, PROJ-123' }];
  it('shows the declared title and hint with legacy fallback for other keys', () => {
    expect(envVariableLabel(fields, 'ticket_number')).toBe('Номер тикета');
    expect(envVariableHint(fields, 'ticket_number')).toBe('Например, PROJ-123');
    expect(envVariableLabel(fields, 'OTHER')).toBe('env.OTHER');
    expect(envVariableHint(fields, 'OTHER')).toBeUndefined();
    expect(envVariableLabel(undefined, 'ticket_number')).toBe('env.ticket_number');
    expect(envVariableLabel([{ key: 'X', title: ' ' }], 'X')).toBe('env.X');
  });
});

describe('collectDeclaredEnvKeys', () => {
  it('uses declarations in YAML order, including fields without template references', () => {
    expect(collectDeclaredEnvKeys([
      { key: 'unused', title: 'Unused' },
      { key: 'ticket_number', title: 'Ticket' },
    ])).toEqual(['unused', 'ticket_number']);
  });

  it('does not infer inputs when declarations are absent', () => {
    expect(collectDeclaredEnvKeys()).toEqual([]);
    expect(collectDeclaredEnvKeys(null)).toEqual([]);
    expect(collectDeclaredEnvKeys([])).toEqual([]);
  });
});

describe('buildEnvObject (env-переменные)', () => {
  it('trims keys/values and drops blanks', () => {
    expect(buildEnvObject({ ' K ': ' v ', empty: '', zero: 0, nul: null }))
      .toEqual({ K: 'v', zero: 0 });
  });
});
