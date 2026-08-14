/**
 * FlowDebuggerHeader — header-actions (Select проекта + кнопки Stop/Run/Publish/
 * Retry/Recover + Views dropdown) для страницы FlowDebugger. Порт строк 1035-1112
 * v1 (HeaderActionsPortal + всё, что внутри).
 *
 * Условная видимость кнопок определяется flags (runIsActive/runCompleted/runFailed/
 * run.status === 'crashed'), которые композитор вычисляет из useFlowDebugger.
 *
 * DOM/className 1:1 с v1.
 */

import type { MenuProps } from 'antd';
import { Button, Dropdown, Select, Space } from 'antd';
import {
  DownOutlined,
  PlayCircleOutlined,
  StopOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';

import { DEBUG_VIEW_PANELS } from '../lib/flowDebuggerFormat';
import {
  EyeInvisibleOutlined,
  EyeOutlined,
} from '@ant-design/icons';

export interface FlowDebuggerHeaderProps {
  projects: Array<{ id: string; name: string }>;
  selectedProjectId: string | null;
  setSelectedProjectId: (id: string | null) => void;
  selectedRunId: string | null;
  debugCanonicalName: string | null;
  hasDraft: boolean;
  runIsActive: boolean;
  runCompleted: boolean;
  runFailed: boolean;
  runCrashed: boolean;
  starting: boolean;
  stopping: boolean;
  recovering: boolean;
  publishing: boolean;
  hasPublicationRequest: boolean;
  publishLabel: string;
  releaseLabel: string;
  visiblePanels: string[];
  onOpenRunDraft: () => void;
  onStopRun: () => void;
  onPublishDraft: (opts: { release: boolean }) => void;
  onRetryRun: () => void;
  onRecoverRun: () => void;
  onTogglePanel: (key: string) => void;
}

export function FlowDebuggerHeader(props: FlowDebuggerHeaderProps): JSX.Element {
  const { t } = useTranslation();
  const {
    projects, selectedProjectId, setSelectedProjectId,
    selectedRunId, debugCanonicalName, hasDraft,
    runIsActive, runCompleted, runFailed, runCrashed,
    starting, stopping, recovering, publishing, hasPublicationRequest,
    publishLabel, releaseLabel, visiblePanels,
    onOpenRunDraft, onStopRun, onPublishDraft, onRetryRun, onRecoverRun,
    onTogglePanel,
  } = props;

  const viewsMenu: MenuProps = {
    className: 'panels-dropdown-menu',
    items: [
      {
        key: 'show',
        type: 'group',
        label: t('flowDebug.menuShowGroup'),
        children: DEBUG_VIEW_PANELS.map((panel) => {
          const visible = visiblePanels.includes(panel.key);
          return {
            key: panel.key,
            icon: (
              <span className={`flow-debugger-view-menu-icon ${visible ? 'is-visible' : 'is-hidden'}`}>
                {visible ? <EyeOutlined /> : <EyeInvisibleOutlined />}
              </span>
            ),
            label: (
              <span className={`flow-debugger-view-menu-label ${visible ? 'is-visible' : 'is-hidden'}`}>
                {t(panel.labelKey)}
              </span>
            ),
          };
        }),
      },
    ],
    onClick: ({ key }) => onTogglePanel(key),
  };

  return (
    <HeaderActionsPortal>
      <div className="page-header page-header-controls">
        <Space>
          <Select
            style={{ width: 180 }}
            placeholder={t('flowDebug.phSelectProject')}
            value={selectedProjectId || undefined}
            options={projects.map((project) => ({
              value: project.id,
              label: project.name,
            }))}
            onChange={setSelectedProjectId}
          />
          {runIsActive ? (
            <Button
              danger
              icon={<StopOutlined />}
              onClick={onStopRun}
              loading={stopping}
              disabled={stopping || !selectedRunId}
            >
              {t('flowDebug.btnStop')}
            </Button>
          ) : (
            hasDraft && (
              <Button
                type="primary"
                icon={<PlayCircleOutlined />}
                onClick={onOpenRunDraft}
                loading={starting}
                disabled={starting || !selectedProjectId || !debugCanonicalName}
              >
                {t('flowDebug.btnRunDraft')}
              </Button>
            )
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
          {runFailed && (
            <Button danger onClick={onRetryRun}>
              {t('flowDebug.btnRetryNode')}
            </Button>
          )}
          {runCrashed && (
            <Button type="primary" onClick={onRecoverRun} loading={recovering}>
              {t('flowDebug.btnRecoverRun')}
            </Button>
          )}
          <Dropdown trigger={['click']} menu={viewsMenu}>
            <Button>{t('flowDebug.btnViews')} <DownOutlined /></Button>
          </Dropdown>
        </Space>
      </div>
    </HeaderActionsPortal>
  );
}
