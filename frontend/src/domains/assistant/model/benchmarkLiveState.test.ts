import { afterEach, describe, expect, it } from 'vitest';
import { buildBenchmarkChanges, setBenchmarkLiveState } from './benchmarkLiveState';
import { deriveContextKey, derivePageContext } from './pageContext';

const run = '5d6fdf70-b876-465d-86c8-0409c049530c';
const caseId = '364ba55c-d696-46d2-aa44-213f514259f6';
const route = `/benchmark/runs/${run}/cases/${caseId}`;

afterEach(() => setBenchmarkLiveState(null));

describe('benchmark assistant page context', () => {
  it('separates definitions, runs and cases without exposing a benchmark as a production RUN', () => {
    expect(derivePageContext('/benchmark/definition', '').entity_ids).toEqual([{ type: 'BENCHMARK', id: 'definition' }]);
    expect(derivePageContext(route, '').entity_ids).toEqual([
      { type: 'BENCHMARK_RUN', id: run }, { type: 'BENCHMARK_CASE', id: caseId },
    ]);
    const keys = ['/benchmark', '/benchmark/new', '/benchmark/definition', `/benchmark/runs/${run}`, route]
      .map((path) => deriveContextKey(derivePageContext(path, ''), 'draftId'));
    expect(new Set(keys).size).toBe(5);
    expect(keys.every((key) => key && key.length <= 120)).toBe(true);
  });

  it('keeps the editor in its definition chat and scopes the current unsaved form to it', () => {
    const page = derivePageContext('/benchmark/new', '?benchmarkId=one');
    expect(page.mode).toBe('edit');
    expect(deriveContextKey(page)).toBe('benchmark:one');
    setBenchmarkLiveState({ route: page.route, context: { benchmarkId: 'two', step: 'judge' } });
    expect(buildBenchmarkChanges(page)).toEqual([]);
    setBenchmarkLiveState({ route: page.route, context: { benchmarkId: 'one', step: 'judge' } });
    expect(buildBenchmarkChanges(page)[0]?.benchmark?.step).toBe('judge');
    expect(buildBenchmarkChanges(derivePageContext('/benchmark/new', ''))).toEqual([]);
  });

  it('takes the selected attempt at send time including switching A → B → A', () => {
    const page = derivePageContext(route, '');
    for (const evaluationId of ['a', 'b', 'a']) {
      setBenchmarkLiveState({ route, context: { evaluationId, tab: 'log' } });
      expect(buildBenchmarkChanges(page)[0]?.benchmark?.evaluationId).toBe(evaluationId);
      expect(deriveContextKey(page)).toBe(`benchmark-case:${run}:${caseId}`);
    }
    expect(buildBenchmarkChanges(derivePageContext(route + '-other', ''))).toEqual([]);
    setBenchmarkLiveState(null);
    expect(buildBenchmarkChanges(page)).toEqual([]);
  });
});
