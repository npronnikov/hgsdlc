import { describe, expect, it } from 'vitest';
import { parse } from 'yaml';
import { literalParameterValue, parameterRowsError, readJenkinsParameters,
  updateJenkinsParameter, writeJenkinsParameters } from './jenkinsRequestParameters';

const yaml = `# keep this comment
connection:
  baseUrl: https://ci.example
  username: svc
job:
  path: build
  parameters:
    OLD: '\${env.NAME}'
    NUMBER: 1.0
request:
  parameters:
    - name: CUSTOM
      value: 'build-\${run.id}'
      in: body
`;

describe('Jenkins parameter YAML', () => {
  it('keeps legacy semantics and unrelated YAML when editing a new row', () => {
    const rows = readJenkinsParameters(yaml);
    expect(rows[0]).toMatchObject({ name: 'OLD', value: '${env.NAME}', origin: 'legacy' });
    rows[2] = updateJenkinsParameter(rows[2]!, 'value', '${env.RELEASE}');
    const updated = writeJenkinsParameters(yaml, rows);
    expect(updated).toContain('# keep this comment');
    expect(updated).toContain('NUMBER: 1.0');
    expect(parse(updated).job.parameters.OLD).toBe('${env.NAME}');
    expect(parse(updated).request.parameters[0].value).toBe('${env.RELEASE}');
    rows[0] = updateJenkinsParameter(rows[0]!, 'name', 'RENAMED');
    const renamed = writeJenkinsParameters(updated, rows);
    const anotherEdit = writeJenkinsParameters(renamed, rows);
    expect(anotherEdit).toContain('NUMBER: 1.0');
    expect(parse(anotherEdit).job.parameters.RENAMED).toBe('${env.NAME}');
  });

  it('explicitly converts a legacy edited placeholder while preserving a moved literal', () => {
    const old = readJenkinsParameters(yaml)[0]!;
    const edited = updateJenkinsParameter(old, 'value', '${run.id}');
    expect(edited.origin).toBe('request');
    const moved = updateJenkinsParameter(old, 'in', 'header');
    expect(moved).toMatchObject({ origin: 'request', in: 'header', value: '${"$\\{env.NAME}"}' });
    expect(literalParameterValue('"\\\n${x}<#tag>')).toBe('${"\\"\\\\\\n$\\{x}<#tag>"}');
  });

  it('adds and deletes arbitrary parameters and handles an empty list', () => {
    const rows = readJenkinsParameters(yaml);
    const added = [...rows, { name: 'my-custom', value: '', in: 'query' as const, origin: 'request' as const }];
    const updated = writeJenkinsParameters(yaml, added);
    expect(readJenkinsParameters(updated).at(-1)).toMatchObject({ name: 'my-custom', value: '', in: 'query' });
    expect(readJenkinsParameters(writeJenkinsParameters(updated, []))).toEqual([]);
  });

  it('rejects invalid YAML/schema instead of dropping it', () => {
    for (const invalid of ['job: [', 'request: {parameters: wrong}',
      'request: {parameters: [{name: x, value: false, in: body}]}']) {
      expect(() => readJenkinsParameters(invalid)).toThrow();
    }
  });

  it('detects collisions across body/query and case-insensitive headers', () => {
    const row = { name: 'Custom', value: 'x', origin: 'request' as const, in: 'body' as const };
    expect(parameterRowsError([row, { ...row, in: 'query' }])).toBe('duplicate');
    expect(parameterRowsError([{ ...row, in: 'header' }, { ...row, name: 'custom', in: 'header' }])).toBe('duplicate');
    expect(parameterRowsError([row, { ...row, in: 'header' }])).toBeNull();
  });
});
