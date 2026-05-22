/**
 * useDraftYaml — композитор state-логики DraftYamlEditor.
 *
 * Загружает YAML draft-версии (GET /flows/:id/versions/:version через editor/api)
 * и сохраняет изменения (POST /flows/:id/save publish=false через debug/api, с
 * idempotency). Нужен как прослойка между UI-компонентом DraftYamlEditor и
 * машинными границами editor/api + debug/api (R5: UI не импортирует api напрямую,
 * см. 05-decision.md §5.6).
 *
 * Возвращает { flowData, yaml, savedYaml, loading, saving, setYaml, save }.
 *
 * Контракт 1:1 с v1 (строки 128-243): те же поля, те же эффекты; body POST'а
 * дополнен метаданными версии и base_version (FlowService.save иначе их зануляет).
 */

import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';

import { buildDraftSaveBody, fetchFlowVersion, type FlowApiResponse } from '@domains/runtime/flow-editor';
import { saveFlow } from '../api/flowDebugApi';

export interface UseDraftYamlArgs {
  baseFlowId: string | undefined;
  draftVersion: { version: string; canonical_name?: string; publication_status?: string } | undefined;
  onDirtyChange?: (dirty: boolean) => void;
}

export interface UseDraftYamlResult {
  flowData: FlowApiResponse | null;
  yaml: string;
  savedYaml: string;
  loading: boolean;
  saving: boolean;
  setYaml: (next: string) => void;
  save: () => Promise<void>;
}

export function useDraftYaml(args: UseDraftYamlArgs): UseDraftYamlResult {
  const { baseFlowId, draftVersion, onDirtyChange } = args;
  const { t } = useTranslation();
  const draftVersionValue = draftVersion?.version;

  const [flowData, setFlowData] = useState<FlowApiResponse | null>(null);
  const [yaml, setYamlState] = useState('');
  const [savedYaml, setSavedYaml] = useState('');
  const [saving, setSaving] = useState(false);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    if (!baseFlowId || !draftVersionValue) {
      setLoading(false);
      setFlowData(null);
      setYamlState('');
      setSavedYaml('');
      onDirtyChange?.(false);
      return;
    }
    setLoading(true);
    fetchFlowVersion(baseFlowId, draftVersionValue)
      .then((data) => {
        const nextYaml = data.flow_yaml || '';
        setFlowData(data);
        setYamlState(nextYaml);
        setSavedYaml(nextYaml);
        onDirtyChange?.(false);
      })
      .catch((err: unknown) => message.errorFrom(err, t('flowDebug.toastFailedLoadDraft')))
      .finally(() => setLoading(false));
  }, [baseFlowId, draftVersionValue, onDirtyChange, t]);

  useEffect(() => {
    onDirtyChange?.(yaml !== savedYaml);
  }, [onDirtyChange, savedYaml, yaml]);

  useEffect(() => () => {
    onDirtyChange?.(false);
  }, [onDirtyChange]);

  const setYaml = useCallback((next: string) => {
    setYamlState(next);
  }, []);

  const save = useCallback(async (): Promise<void> => {
    if (!flowData || !baseFlowId) return;
    setSaving(true);
    try {
      const response = await saveFlow(
        baseFlowId,
        buildDraftSaveBody(flowData, { flow_yaml: yaml, publish: false }),
      );
      // ответ несёт свежий resource_version — без него второй save подряд получит 409
      setFlowData(response);
      setSavedYaml(yaml);
      onDirtyChange?.(false);
      message.success(t('flowDebug.toastDraftSaved'));
    } catch (err: unknown) {
      message.errorFrom(err, t('flowDebug.toastFailedSaveDraft'));
    } finally {
      setSaving(false);
    }
  }, [baseFlowId, flowData, onDirtyChange, yaml, t]);

  return { flowData, yaml, savedYaml, loading, saving, setYaml, save };
}
