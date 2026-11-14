import { describe, expect, it } from 'vitest';

import { buildEnvObject, collectRequiredEnvVarsFromNodes, envVariableHint, envVariableLabel } from './envVariables';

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

describe('collectRequiredEnvVarsFromNodes (env-переменные)', () => {
  it('collects dot and bracket env refs from ai and command nodes, sorted and deduped', () => {
    const nodes = [
      { type: 'ai', instruction: 'use env.BETA and env["ALPHA"] plus env.BETA again' },
      { type: 'command', instruction: 'write ${env.GAMMA}' },
      { node_kind: 'ai', instruction: "also env['DELTA']" },
    ];
    expect(collectRequiredEnvVarsFromNodes(nodes)).toEqual(['ALPHA', 'BETA', 'DELTA', 'GAMMA']);
  });

  it('does not require command variables with a FreeMarker default', () => {
    const nodes = [
      { type: 'command', instruction: '${env.QA_VALUE} ${env.OPTIONAL!\'qa-default\'} ${env["OTHER"] ! "fallback"}' },
      { type: 'external_command', instruction: '${env.LEGACY}' },
    ];
    expect(collectRequiredEnvVarsFromNodes(nodes)).toEqual(['LEGACY', 'QA_VALUE']);
  });

  it('still requires a variable when another reference has no default', () => {
    const nodes = [{ type: 'command', instruction: '${env.VALUE!"fallback"} ${env.VALUE}' }];
    expect(collectRequiredEnvVarsFromNodes(nodes)).toEqual(['VALUE']);
  });

  it('skips FreeMarker <#assign> left-hand side (dot form)', () => {
    const nodes = [{ type: 'ai', instruction: '<#assign env.TOKEN = env.REAL_TOKEN>curl -H $env.TOKEN' }];
    expect(collectRequiredEnvVarsFromNodes(nodes)).toEqual(['REAL_TOKEN', 'TOKEN']);
  });

  it('skips FreeMarker <#assign> left-hand side (bracket form)', () => {
    const nodes = [{ type: 'ai', instruction: '<#assign env["SHORT"] = env.LONG_NAME>use ${env.SHORT}' }];
    expect(collectRequiredEnvVarsFromNodes(nodes)).toEqual(['LONG_NAME', 'SHORT']);
  });

  it('keeps refs after the assign tag closed and handles multiple assigns', () => {
    const nodes = [{
      type: 'ai',
      instruction: '<#assign env.A = env.SRC><#assign env.B = 1>then env.A and env.B only',
    }];
    expect(collectRequiredEnvVarsFromNodes(nodes)).toEqual(['A', 'B', 'SRC']);
  });

  it('assigned-but-never-used dot variable is NOT required', () => {
    const nodes = [{ type: 'ai', instruction: '<#assign env.TOKEN = "static">plain text only' }];
    expect(collectRequiredEnvVarsFromNodes(nodes)).toEqual([]);
  });

  it('assigned-but-never-used bracket variable is NOT required', () => {
    const nodes = [{ type: 'ai', instruction: '<#assign env["SHORT"] = 1>no refs here' }];
    expect(collectRequiredEnvVarsFromNodes(nodes)).toEqual([]);
  });

  it('returns empty list for empty or non-ai input', () => {
    expect(collectRequiredEnvVarsFromNodes()).toEqual([]);
    expect(collectRequiredEnvVarsFromNodes([{ type: 'human_approval', instruction: 'env.X' }])).toEqual([]);
  });
});

describe('buildEnvObject (env-переменные)', () => {
  it('preserves explicit values and omits only undefined fields', () => {
    expect(buildEnvObject({ ' K ': ' v ', empty: '', zero: 0, nul: null, flag: false, unset: undefined, list: [1], object: { a: 2 } }))
      .toEqual({ K: ' v ', empty: '', zero: 0, nul: null, flag: false, list: [1], object: { a: 2 } });
  });
});
