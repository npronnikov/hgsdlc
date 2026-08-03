/**
 * Общие hook-local типы, которые нужны нескольким под-хукам useBenchmark*.
 *
 * Типы editor/monaco намеренно ослаблены до AnyRecord (как в runtime/run-detail),
 * потому что монако тащится через @monaco-editor/react и его полный контракт
 * сюда тянуть незачем — достаточно сигнатур вызовов, которые реально используются.
 */

import type { AnyRecord, LabArtifactMeta, LabSide, LabSkillVersion } from '../model';

// Monaco handles typed loosely — общий AnyRecord, как и в runtime/run-detail.
export type MonacoEditor = AnyRecord;
export type MonacoNS = AnyRecord;

export interface EditorHandleRegistry {
  current: {
    A: MonacoEditor | null;
    B: MonacoEditor | null;
  };
}

export interface MonacoHandleRegistry {
  current: {
    A: MonacoNS | null;
    B: MonacoNS | null;
  };
}

export interface DecorationIdsRegistry {
  current: {
    A: unknown[];
    B: unknown[];
  };
}

/** Аргументы loadArtifactContent — sink-сеттеры для контента/meta/resourceVersion/dirty. */
export interface LoadArtifactArgs {
  type: string | null | undefined;
  id: string | null | undefined;
  versionId: string | null;
  versions: LabSkillVersion[];
  setContent: (value: string | null) => void;
  setMeta: (value: LabArtifactMeta | null) => void;
  setResourceVersion: (value: number) => void;
  setDirty: (value: boolean) => void;
}

/** Аргументы saveDraft — срез с данных сайд-артефакта + сеттеры, разрешённые для записи. */
export interface SaveDraftArgs {
  side: LabSide;
  type: string | null | undefined;
  id: string | null | undefined;
  content: string | null;
  meta: LabArtifactMeta | null;
  versions: LabSkillVersion[];
  resourceVersion: number;
}
