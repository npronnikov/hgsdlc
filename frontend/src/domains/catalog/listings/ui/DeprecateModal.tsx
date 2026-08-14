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
import { useTranslation } from 'react-i18next';
import type { CatalogItem } from '../model/types';
import type { CatalogResourceKind } from '../model/types';

const { Text } = Typography;

const KIND_TITLE_KEY: Record<CatalogResourceKind, string> = {
  flows: 'catalog.deprecateTitleFlows',
  skills: 'catalog.deprecateTitleSkills',
  subagents: 'catalog.deprecateTitleSubagents',
};

/** У flows текст про "launch and new selections"; у skills/subagents — "new flow selections". */
const KIND_EXCLUSION_HINT_KEY: Record<CatalogResourceKind, string> = {
  flows: 'catalog.exclusionHintFlows',
  skills: 'catalog.exclusionHintSkills',
  subagents: 'catalog.exclusionHintSubagents',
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
  const { t } = useTranslation();
  const canonicalOrId = target?.canonical || target?.id || '';
  return (
    <Modal
      title={t(KIND_TITLE_KEY[kind])}
      open={open}
      onCancel={onCancel}
      onOk={onConfirm}
      okText={t('catalog.deprecate')}
      cancelText={t('common.cancel')}
      confirmLoading={confirming}
    >
      <div style={{ display: 'grid', gap: 8 }}>
        <Text>
          {t('catalog.deprecateBodyPrefix')} <span className="mono">{canonicalOrId}</span> {t('catalog.deprecateBodySuffix')}
        </Text>
        <Text type="secondary">
          {target?.scope === 'team'
            ? t('catalog.deprecateTeamHint')
            : t('catalog.deprecateOrgHint')}
        </Text>
        <Text type="secondary">{t(KIND_EXCLUSION_HINT_KEY[kind])}</Text>
      </div>
    </Modal>
  );
}
