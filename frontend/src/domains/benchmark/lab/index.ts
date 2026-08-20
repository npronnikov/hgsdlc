/**
 * Витрина домена benchmark/lab.
 *
 * Шаг H.ч.2: полноценный перенос pages/BenchmarkLab.jsx (1899L) с декомпозицией на
 *   - model/   — типы + чистые функции (labUtils)
 *   - api/     — машинная граница ui→api: все apiRequest только здесь
 *   - hooks/   — useBenchmarkLab (state + derived + actions)
 *   - ui/      — композитор + 5 state-less таб-компонентов + RunConfig dialog
 *
 * LiveGraph берётся из @domains/runtime/flow-graph (flow-graph компонент; как и в run-launch, debug).
 */

export { BenchmarkLabPage } from './ui';

export * from './model';
export * from './hooks';
export type * from './api';
