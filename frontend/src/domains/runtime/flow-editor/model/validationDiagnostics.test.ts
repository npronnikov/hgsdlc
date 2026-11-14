import { describe, expect, it } from 'vitest';
import { i18n } from '@shared/i18n';
import { readYamlDiagnostics, serverValidationIssue } from './validationDiagnostics';
import { formatValidationMessage } from './formatValidationMessage';

describe('flow editor diagnostics', () => {
  const t = i18n.getFixedT('en');
  it('reports the exact source, location and missing delimiter', () => {
    const yaml = 'id: demo\nnodes: [\n';
    const issue = readYamlDiagnostics(yaml, t).issues[0]!;
    expect(issue.yamlPosition).toEqual({ line: 3, column: 1 });
    expect(issue.yamlSource).toBe(yaml);
    expect(issue.message).toContain('Missing closing ]');
  });
  it('explains duplicate keys and preserves parser details', () => {
    const issue = readYamlDiagnostics('id: first\nid: second', t).issues[0]!;
    expect(issue.message).toContain('Duplicate key');
    expect(issue.message).toContain('Map keys must be unique');
    expect(issue.yamlPosition).toEqual({ line: 2, column: 1 });
  });
  it.each(['', 'text', '[1, 2]', 'nodes: null', 'nodes:\n - null\n - id: 12'])('tolerates unfinished or non-mapping YAML: %s', yaml => {
    expect(() => readYamlDiagnostics(yaml, t)).not.toThrow();
  });
  it('reads node IDs without requiring env_fields or expanding aliases', () => {
    expect(readYamlDiagnostics('nodes:\n - id: work\n - id: done', t)).toEqual({ issues: [], nodeIds: ['work', 'done'] });
  });
  it.each([
    'Node work: invalid allowed_roles value=null',
    'Transition target not found for on_success on node: work -> done',
    'Start AI node requires instruction: work',
    'execution_context source node not found: work -> done',
    '$.nodes[0].group_id: integer found, string expected',
  ])('finds the owning node rather than its target: %s', message => {
    expect(serverValidationIssue(message, ['work', 'done']).nodeId).toBe('work');
  });
  it('does not guess a node from an unrelated file path', () => {
    expect(serverValidationIssue('project path is required: work', ['work']).nodeId).toBeUndefined();
  });
  it('explains schema errors and keeps unknown diagnostics', () => {
    expect(formatValidationMessage("Node work: $: required property 'instruction' not found", t)).toContain('Required field instruction');
    expect(formatValidationMessage('Node work: $.routing_type: is missing but it is required', t)).toContain('Required field $.routing_type');
    expect(formatValidationMessage('Node work: $.instruction: integer found, string expected', t)).toContain('expected type string');
    expect(formatValidationMessage('Future validator: precise explanation', t)).toBe('Future validator: precise explanation');
  });
});
