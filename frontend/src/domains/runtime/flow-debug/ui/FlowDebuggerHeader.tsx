/**
 * FlowDebuggerHeader — запуск draft, меню действий над run, публикация,
 * Views dropdown и post-publish end-state для страницы FlowDebugger.
 * (HeaderActionsPortal + всё, что внутри). Проект выбирается в модале Run Draft
 * (паритет со страницей запуска).
 *
 * Условная видимость кнопок определяется flags (runIsActive/runCompleted/runFailed/
 * run.status === 'crashed'), которые композитор вычисляет из useFlowDebugger.
 *
 * Меню действий соответствует Run Console; debug-специфичные операции остаются здесь.
 */

import { Alert, Button, Dropdown, Space, Tooltip, type MenuProps } from 'antd';
import { useNavigate } from 'react-router-dom';
import {
  AppstoreOutlined,
  DownOutlined,
  HolderOutlined,
  MinusCircleOutlined,
  PlayCircleOutlined,
  ReloadOutlined,
  RollbackOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { HeaderActionsPortal } from '@app/shell';
import { buildPanelsDropdownMenu } from '@domains/runtime/lib';

import type { FlowDebugLaunchBlock } from '../hooks/useFlowDebugger';
import { DEBUG_VIEW_PANELS } from '../lib/flowDebuggerFormat';

export interface FlowDebuggerHeaderProps {
  selectedProjectId: string | null;
  selectedRunId: string | null;
  debugCanonicalName: string | null;
  hasDraft: boolean;
  baseFlowId: string | undefined;
  /** Драфт исчез (опубликован) — страница инертна, ведём в редактор за следующим. */
  draftPublishedEndState: boolean;
  runIsActive: boolean;
  runCompleted: boolean;
  runFailed: boolean;
  runCrashed: boolean;
  canContinueFromNode: boolean;
  starting: boolean;
  stopping: boolean;
  recovering: boolean;
  publishing: boolean;
  hasPublicationRequest: boolean;
  launchBlocked: boolean;
  /** Жёсткая причина блока (ключ i18n + интерполяция) — в tooltip кнопки Run Draft. */
  launchBlockReason: FlowDebugLaunchBlock | null;
  publishLabel: string;
  releaseLabel: string;
  visiblePanels: string[];
  onOpenRunDraft: () => void;
  onStopRun: () => void;
  onPublishDraft: (opts: { release: boolean }) => void;
  onRetryRun: () => void;
  onRecoverRun: () => void;
  onOpenContinuation: () => void;
  onTogglePanel: (key: string) => void;
}

export function FlowDebuggerHeader(props: FlowDebuggerHeaderProps): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const {
    selectedProjectId,
    selectedRunId, debugCanonicalName, hasDraft, baseFlowId, draftPublishedEndState,
    runIsActive, runCompleted, runFailed, runCrashed, canContinueFromNode,
    starting, stopping, recovering, publishing, hasPublicationRequest, launchBlocked,
    launchBlockReason, publishLabel, releaseLabel, visiblePanels,
    onOpenRunDraft, onStopRun, onPublishDraft, onOpenContinuation, onRetryRun, onRecoverRun,
    onTogglePanel,
  } = props;

  const viewsMenu = buildPanelsDropdownMenu({
    panels: DEBUG_VIEW_PANELS,
    visiblePanels,
    t,
    groupLabelKey: 'flowDebug.menuShowGroup',
    onToggle: onTogglePanel,
  });
  const runActions: MenuProps['items'] = [
    ...(canContinueFromNode ? [{ key: 'continue', icon: <RollbackOutlined />,
      label: t('flowDebug.continueFromNode') }] : []),
    ...(runFailed ? [{ key: 'retry', icon: <ReloadOutlined />,
      label: t('runConsole.retryNode') }] : []),
    ...(runCrashed ? [{ key: 'recover', icon: <ReloadOutlined />,
      label: t('runConsole.recoverRun'), disabled: recovering }] : []),
    ...(runIsActive ? [{ key: 'stop', danger: true, icon: <MinusCircleOutlined />,
      label: t('runConsole.stop'), disabled: stopping }] : []),
  ];
  const onRunAction: MenuProps['onClick'] = ({ key }) => {
    if (key === 'continue') onOpenContinuation();
    if (key === 'retry') onRetryRun();
    if (key === 'recover') onRecoverRun();
    if (key === 'stop') onStopRun();
  };

  return (
    <HeaderActionsPortal>
      <div className="page-header page-header-controls">
        <Space>
          {!runIsActive && hasDraft && (
            <Tooltip title={selectedProjectId && launchBlocked && launchBlockReason
              ? t(launchBlockReason.key, launchBlockReason.values)
              : undefined}>
              <span>
                <Button
                  type="primary"
                  icon={<PlayCircleOutlined />}
                  data-testid={TESTIDS.flowDebug.runDraftOpen}
                  onClick={onOpenRunDraft}
                  loading={starting}
                  disabled={starting || !debugCanonicalName}
                >
                  {t('flowDebug.btnRunDraft')}
                </Button>
              </span>
            </Tooltip>
          )}
          {selectedRunId && runActions.length > 0 && (
            <Dropdown trigger={['click']} menu={{ items: runActions, onClick: onRunAction }}>
              <Button type="primary" icon={<HolderOutlined aria-hidden="true" />}>
                {t('runConsole.actions')} <DownOutlined />
              </Button>
            </Dropdown>
          )}
          {runCompleted && hasDraft && (
            <Dropdown
              trigger={['click']}
              menu={{
                items: [
                  { key: 'minor', label: publishLabel },
                  { key: 'major', label: releaseLabel },
                ],
                onClick: ({ key }) => {
                  onPublishDraft({ release: key === 'major' });
                },
              }}
              disabled={publishing || hasPublicationRequest}
            >
              <Button
                type="primary"
                loading={publishing}
                disabled={publishing || hasPublicationRequest}
              >
                {hasPublicationRequest ? t('flowDebug.btnPublicationRequested') : t('flowDebug.btnPublishDraft')} <DownOutlined />
              </Button>
            </Dropdown>
          )}
          {draftPublishedEndState && baseFlowId && (
            <>
              <Alert
                type="info"
                showIcon
                message={t('flowDebug.alertDraftPublished')}
                style={{ padding: '2px 8px', margin: 0 }}
              />
              <Button
                type="primary"
                onClick={() => navigate(`/flows/${encodeURIComponent(baseFlowId)}`)}
              >
                {t('flowDebug.btnOpenFlowEditor')}
              </Button>
            </>
          )}
          <Dropdown trigger={['click']} menu={viewsMenu}>
            <Button type="text" icon={<AppstoreOutlined />}>
              {t('flowDebug.btnViews')} <DownOutlined />
            </Button>
          </Dropdown>
        </Space>
      </div>
    </HeaderActionsPortal>
  );
}
