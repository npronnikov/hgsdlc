/**
 * DraftYamlEditor — порт одноимённой функции из FlowDebugger.jsx .
 *
 * Monaco-редактор YAML-черновика. Грузит контент и сохраняет его через хук
 * useDraftYaml (тот, в свою очередь, ходит в debug/api + editor/api — R5 машинная
 * граница: UI не импортирует api напрямую). Сообщает dirty-state наверх через
 * onDirtyChange (чтобы блокировать run/publish).
 *
 * Контракт DOM/className 1:1 с v1.
 */

import { Button, Spin, Tooltip, Typography } from 'antd';
import { MonacoEditor as Editor } from '@shared/ui/MonacoEditor';
import { useTranslation } from 'react-i18next';

import { useDraftYaml } from '../hooks/useDraftYaml';

const { Text } = Typography;

// драфт в этих статусах заблокирован бэкендом: любой save = 400 «Flow draft is locked»
const LOCKED_PUBLICATION_STATUSES = new Set(['pending_approval', 'approved', 'publishing', 'published']);

export interface DraftYamlEditorProps {
  baseFlowId: string | undefined;
  draftVersion: { version: string; canonical_name?: string; publication_status?: string } | undefined;
  monacoTheme: string;
  onSaved?: (resourceVersion: number) => void | Promise<void>;
  onDirtyChange?: (dirty: boolean) => void;
}

export function DraftYamlEditor({
  baseFlowId,
  draftVersion,
  monacoTheme,
  onSaved,
  onDirtyChange,
}: DraftYamlEditorProps): JSX.Element {
  const { t } = useTranslation();
  const draft = useDraftYaml({ baseFlowId, draftVersion, onDirtyChange });
  const { flowData, yaml, loading, saving, setYaml, save } = draft;
  const lockedByPublication = LOCKED_PUBLICATION_STATUSES.has(
    String(draftVersion?.publication_status || '').toLowerCase(),
  );

  const handleSave = async (): Promise<void> => {
    const result = await save();
    if (result.success) await onSaved?.(result.resourceVersion);
  };

  if (!draftVersion) {
    return (
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
        <Text type="secondary">{t('flowDebug.emptyNoDraftVersion')}</Text>
      </div>
    );
  }

  if (loading) {
    return (
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
        <Spin />
      </div>
    );
  }

  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
      <div style={{ padding: '6px 12px', borderBottom: '1px solid var(--border)', background: 'var(--surface)', display: 'flex', justifyContent: 'flex-end', flexShrink: 0 }}>
        <Tooltip title={lockedByPublication ? t('flowDebug.toastDraftLocked') : undefined}>
          <span>
            <Button type="primary" size="small" onClick={handleSave} loading={saving} disabled={!flowData || lockedByPublication}>
              {t('flowDebug.btnSaveDraft')}
            </Button>
          </span>
        </Tooltip>
      </div>
      <div style={{ flex: 1, minHeight: 0 }}>
        <Editor
          height="100%"
          language="yaml"
          value={yaml}
          onChange={(v) => setYaml(v || '')}
          options={{ minimap: { enabled: false }, wordWrap: 'on', scrollBeyondLastLine: false }}
          theme={monacoTheme}
        />
      </div>
    </div>
  );
}
