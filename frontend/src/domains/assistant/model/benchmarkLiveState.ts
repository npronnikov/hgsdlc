import { AssistantScreen, type BenchmarkLiveContext, type ChatChange, type DerivedPageContext } from './pageContext';

let snapshot: { route: string; context: BenchmarkLiveContext } | null = null;

export function setBenchmarkLiveState(next: typeof snapshot): void {
  snapshot = next;
}

/** Resolve at send time; a snapshot from another route or editor must never leak into this turn. */
export function buildBenchmarkChanges(page: DerivedPageContext): ChatChange[] {
  if (page.screen !== AssistantScreen.Benchmark || !snapshot || snapshot.route !== page.route) return [];
  if (page.route === '/benchmark/new'
    && (page.entity_ids.find((e) => e.type === 'BENCHMARK')?.id ?? undefined) !== snapshot.context.benchmarkId) return [];
  return [{ benchmark: snapshot.context }];
}
