/**
 * PublishPipeline — state-less секция publish-tab (run-level панель, не выбран узел).
 * Хедер + 4 мета-карточки + 3 stage-карточки (publish/push/pr) + diagnostics.
 *
 * Источник: frontend/src/components/run/NodeDetailPanel.jsx → run-level publish tab
 * (строки 929-1047).
 */

import { type ReactNode } from 'react';
import { Button, Card, Col, Collapse, Descriptions, Row, Space, Typography } from 'antd';
import {
  BranchesOutlined,
  CheckCircleOutlined,
  CloudUploadOutlined,
  CloseCircleOutlined,
  LinkOutlined,
  LoadingOutlined,
  MinusCircleOutlined,
  SyncOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import { StatusTag } from '@shared/index';
import { DIRECT_PUSH_ERROR_HINTS, shortSha, type RunLike, type RunRepositoryLike } from '../model';

const { Text, Title } = Typography;

// Предпаблиш-фаза: run активен, но ещё не дошёл до publish-стадии.
// Сознательное подмножество ACTIVE_RUN_STATUSES (без waiting_publish/publish_failed —
// там publish уже идёт/упал, заголовок другой). Не канон, локальная семантика tab'а.
const PRE_PUBLISH_RUN_STATUSES = ['created', 'running', 'waiting_gate', 'human_takeover'] as const;

interface PublishStage {
  key: string;
  label: string;
  status: string | null | undefined;
  hint: ReactNode;
}

export interface PublishPipelineProps {
  run: RunLike | null;
  primaryRunRepository: RunRepositoryLike | null;
  publishPhaseVisible: boolean;
  publishCommitSha: string | null;
  publishPrUrl: string | null;
  publishPrNumber: number | null;
  retryPublishLoading: boolean;
  onRetryPublish: () => void;
}

function publishStageClass(status: string | null | undefined): string {
  if (status === 'succeeded') return 'is-success';
  if (status === 'failed') return 'is-failed';
  if (status === 'running' || status === 'pending') return 'is-active';
  if (status === 'skipped') return 'is-muted';
  return 'is-default';
}

function publishStageIcon(stageKey: string, status: string | null | undefined): JSX.Element {
  if (status === 'running') return <LoadingOutlined />;
  if (status === 'pending') return <SyncOutlined />;
  if (status === 'succeeded') return <CheckCircleOutlined />;
  if (status === 'failed') return <CloseCircleOutlined />;
  if (status === 'skipped') return <MinusCircleOutlined />;
  if (stageKey === 'push') return <CloudUploadOutlined />;
  if (stageKey === 'pr') return <BranchesOutlined />;
  return <SyncOutlined />;
}

function publishHeadline(run: RunLike | null, t: TFunction): string {
  if (!run) {
    return t('runInfo.publishPipeline');
  }
  if ((PRE_PUBLISH_RUN_STATUSES as readonly string[]).includes(run.status ?? '')) {
    return t('runInfo.publishNotStarted');
  }
  if (['failed', 'cancelled', 'crashed'].includes(run.status ?? '')) {
    return t('runInfo.publishSkipped');
  }
  if (run.publish_status === 'failed') {
    return t('runInfo.publishFailed');
  }
  if (run.publish_status === 'succeeded' && run.publish_mode === 'pr') {
    return t('runInfo.publishedWithPr');
  }
  if (run.publish_status === 'succeeded' && run.publish_mode === 'branch') {
    return t('runInfo.publishedToBranch');
  }
  if (run.publish_status === 'succeeded' && run.publish_mode === 'direct_push') {
    return t('runInfo.publishedDirect');
  }
  if (run.publish_status === 'succeeded' && run.publish_mode === 'local') {
    return t('runInfo.publishedLocally');
  }
  if (run.publish_status === 'running') {
    return t('runInfo.publishingInProgress');
  }
  if (run.publish_status === 'pending') {
    return t('runInfo.awaitingPublish');
  }
  return t('runInfo.publishPipeline');
}

function publishSubtitle(run: RunLike | null, t: TFunction): string {
  if (!run) {
    return t('runInfo.publishModeNotSet');
  }
  if ((PRE_PUBLISH_RUN_STATUSES as readonly string[]).includes(run.status ?? '')) {
    return t('runInfo.workflowInProgress');
  }
  if (['failed', 'cancelled', 'crashed'].includes(run.status ?? '')) {
    return t('runInfo.runEndedBeforePublish');
  }
  if (run.publish_mode === 'branch') {
    return t('runInfo.subtitleBranch');
  }
  if (run.publish_mode === 'direct_push') {
    return t('runInfo.subtitleDirectPush');
  }
  if (run.publish_mode === 'local') {
    return t('runInfo.subtitleLocal');
  }
  if (run.publish_mode === 'pr') {
    return t('runInfo.subtitlePr');
  }
  return t('runInfo.publishModeNotSet');
}

export function PublishPipeline({
  run,
  primaryRunRepository,
  publishPhaseVisible,
  publishCommitSha,
  publishPrUrl,
  publishPrNumber,
  retryPublishLoading,
  onRetryPublish,
}: PublishPipelineProps): JSX.Element {
  const { t } = useTranslation();
  const directPushErrorHint = run?.publish_mode === 'direct_push'
    ? DIRECT_PUSH_ERROR_HINTS[run?.error_code ?? ''] || null
    : null;

  const publishStages: PublishStage[] = [
    {
      key: 'publish',
      label: t('runInfo.stagePublish'),
      status: publishPhaseVisible ? run?.publish_status : null,
      hint: run?.publish_mode === 'pr' ? t('runInfo.hintPublishPr') : t('runInfo.hintPublishBranch'),
    },
    {
      key: 'push',
      label: t('runInfo.stagePush'),
      status: publishPhaseVisible ? primaryRunRepository?.push_status : null,
      hint: run?.publish_mode === 'direct_push'
        ? t('runInfo.hintPushDirect')
        : t('runInfo.hintPushBranch'),
    },
    {
      key: 'pr',
      label: t('runInfo.stagePr'),
      status: publishPhaseVisible ? primaryRunRepository?.pr_status : null,
      hint: t('runInfo.hintPr'),
    },
  ];

  return (
    <div className="publish-tab-layout">
      <Card className="publish-hero-card" bordered={false}>
        <div className="publish-hero-head">
          <div>
            <Text className="publish-eyebrow">{t('runInfo.delivery')}</Text>
            <Title level={4} className="publish-hero-title">{publishHeadline(run, t)}</Title>
            <Text type="secondary">{publishSubtitle(run, t)}</Text>
          </div>
          <Space wrap size={[8, 8]} className="publish-hero-tags">
            <StatusTag value={run?.publish_mode} />
            {publishPhaseVisible && <StatusTag value={run?.publish_status} />}
            {run?.status === 'publish_failed' && (
              <Button type="primary" onClick={onRetryPublish} loading={retryPublishLoading}>
                {t('runInfo.retryPublish')}
              </Button>
            )}
          </Space>
        </div>
        <Row gutter={[10, 10]} className="publish-meta-grid">
          <Col xs={24} md={12} xl={6}>
            <div className="publish-meta-card">
              <Text className="publish-meta-label">{t('runInfo.workBranch')}</Text>
              <div className="publish-meta-value mono">{run?.work_branch || '—'}</div>
            </div>
          </Col>
          <Col xs={24} md={12} xl={6}>
            <div className="publish-meta-card">
              <Text className="publish-meta-label">{t('runInfo.prStrategy')}</Text>
              <div className="publish-meta-value">{run?.pr_commit_strategy || '—'}</div>
            </div>
          </Col>
          <Col xs={24} md={12} xl={6}>
            <div className="publish-meta-card">
              <Text className="publish-meta-label">{t('runInfo.finalCommit')}</Text>
              <div className="publish-meta-value mono">{shortSha(publishCommitSha)}</div>
            </div>
          </Col>
          <Col xs={24} md={12} xl={6}>
            <div className="publish-meta-card">
              <Text className="publish-meta-label">PR</Text>
              <div className="publish-meta-value">
                {publishPrNumber ? `#${publishPrNumber}` : '—'}
              </div>
            </div>
          </Col>
        </Row>
      </Card>

      <Row gutter={[10, 10]}>
        {publishStages.map((stage) => (
          <Col xs={24} lg={8} key={stage.key}>
            <div className={`publish-stage-card ${publishStageClass(stage.status)}`}>
              <div className="publish-stage-head">
                <span className="publish-stage-icon">{publishStageIcon(stage.key, stage.status)}</span>
                <div>
                  <div className="publish-stage-label">{stage.label}</div>
                  <Text className="publish-stage-hint">{stage.hint}</Text>
                </div>
              </div>
              <div className="publish-stage-footer">
                {stage.status ? <StatusTag value={stage.status} /> : <Text type="secondary">{t('runInfo.notStarted')}</Text>}
              </div>
            </div>
          </Col>
        ))}
      </Row>

      {publishPrUrl && (
        <Card size="small" className="publish-link-card">
          <Space size={8} wrap>
            <LinkOutlined />
            <Text strong>{t('runInfo.pullRequestLabel')}</Text>
            <a href={publishPrUrl} target="_blank" rel="noreferrer" className="publish-pr-link">{publishPrUrl}</a>
          </Space>
        </Card>
      )}

      {(run?.publish_error_step || run?.error_message) && (
        <Card size="small" className="publish-error-card">
          <Space direction="vertical" size={6} style={{ width: '100%' }}>
            <Text strong className="publish-error-title">{t('runInfo.publishDiagnostics')}</Text>
            <Text>
              <Text strong>{t('runInfo.step')}</Text> {run?.publish_error_step || '—'}
            </Text>
            {directPushErrorHint && (
              <Text type="warning">{directPushErrorHint}</Text>
            )}
            <pre className="code-block publish-error-message">{run?.error_message || t('runInfo.noErrorMessage')}</pre>
          </Space>
        </Card>
      )}

      <Collapse
        size="small"
        items={[
          {
            key: 'technical',
            label: t('runInfo.technicalDetails'),
            children: (
              <Descriptions bordered size="small" column={1}>
                <Descriptions.Item label={t('runInfo.workBranch')}>{run?.work_branch || '—'}</Descriptions.Item>
                <Descriptions.Item label={t('runInfo.repository')}>{primaryRunRepository?.alias || '—'}</Descriptions.Item>
                <Descriptions.Item label={t('runInfo.publishMode')}>{run?.publish_mode || '—'}</Descriptions.Item>
                <Descriptions.Item label={t('runInfo.prCommitStrategy')}>{run?.pr_commit_strategy || '—'}</Descriptions.Item>
                <Descriptions.Item label={t('runInfo.publishErrorStep')}>{run?.publish_error_step || '—'}</Descriptions.Item>
                <Descriptions.Item label={t('runInfo.finalCommitSha')}>{publishCommitSha || '—'}</Descriptions.Item>
                <Descriptions.Item label={t('runInfo.prUrl')}>
                  {publishPrUrl ? (
                    <a href={publishPrUrl} target="_blank" rel="noreferrer">{publishPrUrl}</a>
                  ) : '—'}
                </Descriptions.Item>
                <Descriptions.Item label={t('runInfo.prNumber')}>{publishPrNumber ?? '—'}</Descriptions.Item>
              </Descriptions>
            ),
          },
        ]}
      />
    </div>
  );
}
