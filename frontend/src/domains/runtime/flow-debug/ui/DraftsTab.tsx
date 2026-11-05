/**
 * DraftsTab — вкладка "Edit Draft" центральной колонки композитора FlowDebugger.
 * Порт строк 1303-1311 v1 (рендер DraftYamlEditor для centerTab === 'edit').
 *
 * Это тонкая обёртка над DraftYamlEditor — держит монако-тему и колбэки. Сам
 * DraftYamlEditor грузит/сохраняет YAML через debug/api (R5 машинная граница).
 *
 * DOM 1:1 с v1.
 */

import { DraftYamlEditor } from './DraftYamlEditor';
import type { DraftVersion } from '../hooks/useFlowDebugger';

export interface DraftsTabProps {
  baseFlowId: string | undefined;
  draftVersion: DraftVersion | undefined;
  monacoTheme: string;
  onSaved: (resourceVersion: number) => void | Promise<void>;
  onDirtyChange: (dirty: boolean) => void;
}

export function DraftsTab({
  baseFlowId,
  draftVersion,
  monacoTheme,
  onSaved,
  onDirtyChange,
}: DraftsTabProps): JSX.Element {
  return (
    <DraftYamlEditor
      baseFlowId={baseFlowId}
      draftVersion={draftVersion}
      monacoTheme={monacoTheme}
      onSaved={onSaved}
      onDirtyChange={onDirtyChange}
    />
  );
}
