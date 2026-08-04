/**
 * Витрина ui-слоя домена benchmark/lab.
 *
 * Композитор BenchmarkLabPage держит общее состояние через useBenchmarkLab;
 * таб-компоненты — state-less. Содержимое табов Workbench вынесено в
 * LabWorkbenchPanels (GraphTabContent/ResultsTabContent/EditTabContent).
 */

export { BenchmarkLabPage } from './BenchmarkLabPage';
export { LabVersionsTab } from './LabVersionsTab';
export { LabRunsTab } from './LabRunsTab';
export { LabWorkbenchTab } from './LabWorkbenchTab';
export {
  GraphTabContent,
  ResultsTabContent,
  EditTabContent,
  type ResultFileWithMeta,
} from './LabWorkbenchPanels';
export { LabInfoTab } from './LabInfoTab';
export { LabVerdictTab } from './LabVerdictTab';
export { BenchmarkRunConfigDialog } from './BenchmarkRunConfigDialog';
