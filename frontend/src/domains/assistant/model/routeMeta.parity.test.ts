import { describe, it, expect } from 'vitest';
import { routeMeta } from '@app/shell';
import { ROUTE_SCREEN_MAP, AssistantScreen, deriveAssistantScreen } from './pageContext';

/**
 * routeMeta ↔ ROUTE_SCREEN_MAP parity (#23). routeMeta (@app/shell) is the app's
 * route registry; ROUTE_SCREEN_MAP (assistant/model) is the route→AssistantScreen
 * contract. They must stay 1:1 so a route added to the shell never silently
 * degrades to UNKNOWN in the assistant prompt, and an assistant mapping never
 * references a route the shell no longer mounts.
 *
 * (The two maps cannot be merged into one without an import cycle — routeMeta
 * would need AssistantScreen from the assistant domain, and the assistant model
 * would read it back from @app/shell. This test is the single-source guard.)
 */
describe('routeMeta ↔ ROUTE_SCREEN_MAP parity (#23)', () => {
  const routeKeys = Object.keys(routeMeta).sort();
  const screenKeys = Object.keys(ROUTE_SCREEN_MAP).sort();

  it('every routeMeta route has an assistant screen mapping', () => {
    const missing = routeKeys.filter((k) => !(k in ROUTE_SCREEN_MAP));
    expect(missing, `routes without a screen: ${missing.join(', ')}`).toEqual([]);
  });

  it('no assistant screen mapping references a route absent from routeMeta', () => {
    const orphan = screenKeys.filter((k) => !(k in routeMeta));
    expect(orphan, `orphan screen routes: ${orphan.join(', ')}`).toEqual([]);
  });

  it('route sets are identical (no drift)', () => {
    expect(screenKeys).toEqual(routeKeys);
  });

  it('every routeMeta route resolves to a non-UNKNOWN screen', () => {
    const unknown = routeKeys.filter((k) => deriveAssistantScreen(k) === AssistantScreen.Unknown);
    expect(unknown, `UNKNOWN screens: ${unknown.join(', ')}`).toEqual([]);
  });
});

/**
 * Pin the canonical AssistantScreen enum values (#23 contract half). The other
 * half — Java↔TS codegen — is tracked separately (build-step owner); this at
 * least makes any FE-side rename/removal an explicit, visible break.
 */
describe('AssistantScreen enum is stable', () => {
  it('exposes the canonical 30 values (UNKNOWN included)', () => {
    const expected = [
      'OVERVIEW', 'ANALYTICS', 'PROJECTS', 'PROJECT_SETTINGS', 'AUTONOMY', 'FLOWS',
      'FLOW_EDITOR', 'FLOW_DEBUG', 'SKILLS', 'SKILL_EDITOR', 'SUBAGENTS',
      'SUBAGENT_EDITOR', 'REQUESTS', 'PRODUCT_PIPELINE', 'RUN_LAUNCH',
      'SCHEDULE', 'RUN_CONSOLE', 'GATES_INBOX', 'HUMAN_GATE', 'AUDIT_RUNTIME',
      'AUDIT_AGENT', 'AUDIT_REVIEW', 'PROMPT_PACKAGE', 'ARTIFACTS',
      'DELTA_SUMMARY', 'BENCHMARK', 'BENCHMARK_LAB', 'SETTINGS', 'USERS',
      'UNKNOWN',
    ];
    const values = Object.values(AssistantScreen);
    // Order-insensitive: a cosmetic enum reorder is not a contract change, but a
    // rename/removal/cardinality change is. Pin membership + size, not order.
    expect(values).toHaveLength(expected.length);
    expect([...values].sort()).toEqual([...expected].sort());
  });
});
