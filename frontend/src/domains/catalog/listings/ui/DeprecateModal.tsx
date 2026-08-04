/**
 * DeprecateModal — модал депрекации ресурса (flows/skills/subagents).
 * Порт дословный из <Modal title="Deprecate X?"> в {Flows,Skills,Subagents}.jsx.
 *
 * Текст title/body параметризуется kind: "Deprecate flow?" | "Deprecate skill?" | "Deprecate subagent?".
 * Подсказка про "excluded from launch and new selections" (flows) vs "excluded from new flow selections"
 * (skills/subagents) — как в source.
 *
 * Только UI: мутацию делает CatalogListPage через catalogApi.deprecate; здесь — onOk/onCancel колбэки.
 */

import { Modal, Typography } from 'antd';
import type { CatalogItem } from '../model/types';
import type { CatalogResourceKind } from '../model/types';

const { Text } = Typography;

const KIND_TITLE: Record<CatalogResourceKind, string> = {
  flows: 'Deprecate flow?',
  skills: 'Deprecate skill?',
  subagents: 'Deprecate subagent?',
};

/** У flows текст про "launch and new selections"; у skills/subagents — "new flow selections". */
const KIND_EXCLUSION_HINT: Record<CatalogResourceKind, string> = {
  flows: 'After publication this flow will be excluded from launch and new selections.',
  skills: 'After publication this skill will be excluded from new flow selections.',
  subagents: 'After publication this subagent will be excluded from new flow selections.',
};

export interface DeprecateModalProps {
  kind: CatalogResourceKind;
  open: boolean;
  target: CatalogItem | null;
  confirming: boolean;
  onCancel: () => void;
  onConfirm: () => void;
}

export function DeprecateModal(props: DeprecateModalProps): JSX.Element {
  const { kind, open, target, confirming, onCancel, onConfirm } = props;
  const canonicalOrId = target?.canonical || target?.id || '';
  return (
    <Modal
      title={KIND_TITLE[kind]}
      open={open}
      onCancel={onCancel}
      onOk={onConfirm}
      okText="Deprecate"
      cancelText="Cancel"
      confirmLoading={confirming}
    >
      <div style={{ display: 'grid', gap: 8 }}>
        <Text>
          A publication request will be created for <span className="mono">{canonicalOrId}</span> with lifecycle_status=deprecated.
        </Text>
        <Text type="secondary">
          {target?.scope === 'team'
            ? 'After approval, deprecation will be finalized in DB without PR.'
            : 'After approval, deprecation will be published via Pull Request to catalog.'}
        </Text>
        <Text type="secondary">{KIND_EXCLUSION_HINT[kind]}</Text>
      </div>
    </Modal>
  );
}
