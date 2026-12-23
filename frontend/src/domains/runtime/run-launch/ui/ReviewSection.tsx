/**
 * ReviewSection — правая колонка страницы RunLaunch: предпросмотр графа flow.
 * Порт 1:1 из frontend/src/pages/RunLaunch.jsx:886-912 (run-launch-preview-card).
 *
 * Секция «Flow Parameters» (skills/subagents) перенесена обратно в левую колонку
 * под «Launch Parameters» — внутрь Form в RunLaunchPage, как в исходном v1
 * (RunLaunch.jsx:855-881). Здесь остаётся только preview-card с LiveGraph —
 * иначе Flow Parameters оказывался в правой колонке рядом с preview, а не под
 * Launch Parameters.
 *
 * R9 DOM-контракт: классы `run-launch-preview-card`, `flow-launch-dialog`,
 * `flow-preview-placeholder`, `flow-preview-canvas`, `flow-canvas`, `card-muted`
 * сохранены дословно.
 *
 * Машинная граница: LiveGraph импортируется из @domains/runtime/flow-graph
 * (flow-graph компонент).
 */

import { Card } from 'antd';
import { useTranslation } from 'react-i18next';
import { LiveGraph } from '@domains/runtime/flow-graph';
import type { UseRunLaunchResult } from '../hooks';

interface ReviewSectionProps {
  vm: UseRunLaunchResult;
  visible?: boolean;
}

export function ReviewSection({ vm, visible = true }: ReviewSectionProps): JSX.Element | null {
  const { t } = useTranslation();
  if (!visible) return null;
  const { launchConfig, selectedFlowId } = vm;
  return (
    <Card className="run-launch-preview-card">
      <div className="flow-launch-dialog">
        {launchConfig?.loading && <div className="card-muted">{t('runLaunch.loadingConfiguration')}</div>}
        {!launchConfig?.loading && !selectedFlowId && (
          <div className="flow-preview-placeholder card-muted">{t('runLaunch.selectFlowToLaunch')}</div>
        )}
        {!launchConfig?.loading && selectedFlowId && !launchConfig?.flow && (
          <div className="flow-preview-placeholder card-muted">{t('runLaunch.noFlowsAvailable')}</div>
        )}
        {!launchConfig?.loading &&
          selectedFlowId &&
          launchConfig?.flow &&
          !launchConfig?.flowSnapshot && (
            <div className="flow-preview-placeholder card-muted">
              {t('runLaunch.flowPreviewUnavailable')}
            </div>
          )}
        {!launchConfig?.loading && launchConfig?.flowSnapshot && (
          <div className="flow-preview-canvas flow-canvas">
            <LiveGraph
              flowSnapshot={launchConfig.flowSnapshot as never}
              nodeExecutions={[]}
              activeNodeId={null}
              isActive={false}
              onNodeClick={undefined}
            />
          </div>
        )}
      </div>
    </Card>
  );
}
