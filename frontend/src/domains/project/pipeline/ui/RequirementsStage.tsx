/**
 * RequirementsStage — state-less блок composer'а в running-режиме (Cancel orb).
 * Порт дословный render-блока `.vp-cancel-dock` из pages/ProductPipelineMvp.jsx.
 *
 * В v1 composer отображает либо текстовое поле (idle), либо док отмены (running).
 * Здесь вынесена только running-ветка (ComposerCancelOrb), чтобы RunStage/Composer
 * были state-less.
 */

import { Button } from 'antd';
import { CloseCircleFilled } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

interface RequirementsStageProps {
  stopping: boolean;
  isCancelDisabled: boolean;
  onCancel: () => void;
}

export function RequirementsStage({
  stopping,
  isCancelDisabled,
  onCancel,
}: RequirementsStageProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <div
      className={`vp-cancel-dock ${stopping ? 'is-returning' : 'is-running'} ${isCancelDisabled ? 'is-disabled' : ''}`}
    >
      <span className="vp-cancel-ring vp-cancel-ring-1" />
      <span className="vp-cancel-ring vp-cancel-ring-2" />
      <span className="vp-cancel-ring vp-cancel-ring-3" />
      <Button
        type="primary"
        size="large"
        danger
        icon={<CloseCircleFilled />}
        className="vp-cancel-orb-btn"
        onClick={onCancel}
        disabled={isCancelDisabled}
      >
        {t('common.cancel')}
      </Button>
    </div>
  );
}
