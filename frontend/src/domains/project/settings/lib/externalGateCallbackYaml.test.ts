import { describe, expect, it } from 'vitest';
import { parse } from 'yaml';
import { withCallbackParameter } from './externalGateCallbackYaml';

describe('withCallbackParameter', () => {
  it('adds a visible callback default while preserving legacy literals and comments', () => {
    const source = '# connection\nconnection: {}\njob:\n  path: build\n  parameters:\n    LITERAL: "${env.NAME}"\n';
    const updated = withCallbackParameter(source);
    expect(updated).toContain('# connection');
    expect(parse(updated).job.parameters.LITERAL).toBe('${env.NAME}');
    expect(parse(updated).request.parameters).toEqual([
      { name: 'HGSDLC_CALLBACK_URL', value: '${gate.callback_url}', in: 'body' },
    ]);
    expect(withCallbackParameter(updated)).toBe(updated);
  });

  it('preserves a custom callback name and placement without adding a second parameter', () => {
    const source = 'request:\n  parameters:\n    - {name: Return-To, value: \'${gate["callback_url"]}\', in: header}\n';
    expect(withCallbackParameter(source)).toBe(source);
  });

  it('does not overwrite a conflicting literal in GitLab variables', () => {
    const source = 'project: {id: demo, ref: main, variables: {HGSDLC_CALLBACK_URL: literal}}';
    const updated = parse(withCallbackParameter(source));
    expect(updated.project.variables.HGSDLC_CALLBACK_URL).toBe('literal');
    expect(updated.request.parameters[0].name).toBe('HGSDLC_CALLBACK_URL_2');
  });

  it.each(['job: [', 'request: null', 'request: {parameters: broken}'])('rejects invalid YAML without replacing it: %s', source => {
    expect(() => withCallbackParameter(source)).toThrow();
  });
});
