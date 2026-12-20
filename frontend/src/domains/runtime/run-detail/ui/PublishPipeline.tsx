/**
 * PublishPipeline — state-less секция publish-tab (run-level панель, не выбран узел).
 * Хедер + 2 мета-карточки + репо-строки PR-группы: по строке на репозиторий рана,
 * в начале строки чип репозитория, далее 2 кубика-стадий (commit/pr); в pr-кубике —
 * живой статус PR (prStates, поллинг GET /runs/<id>/pr-states в NodeDetailPanel,
 * активен только в статусе awaiting_merge).
 *
 * Источник: frontend/src/components/run/NodeDetailPanel.jsx → run-level publish tab
 * (строки 929-1047); репо-строки — концепция «Репо-строки» (docs/tasks/multirepo-pr-concept.md).
 * Мёрдж платформа не выполняет: PR-ы открывает агент, слияние делает человек в GitVerse;
 * ран в awaiting_merge завершится сам (серверный шедулер), когда все PR смёрджены.
 */

import { type ReactNode } from 'react';
import { Button, Card, Col, Collapse, Descriptions, Empty, Row, Space, Typography } from 'antd';
import {
  BranchesOutlined,
  CheckCircleOutlined,
  CloseCircleOutlined,
  LoadingOutlined,
  MinusCircleOutlined,
  SyncOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import { StatusTag } from '@shared/index';
import { DIRECT_PUSH_ERROR_HINTS, PUBLISH_ERROR_HINTS, shortSha, type RunLike, type RunPrStateLike, type RunRepositoryLike } from '../model';
import { useAuditEvents } from '../hooks/useAuditEvents';
import { usePrStates } from '../hooks/usePrStates';

const { Text, Title } = Typography;

// Предпаблиш-фаза: run активен, но ещё не дошёл до publish-стадии.
// Сознательное подмножество ACTIVE_RUN_STATUSES (без waiting_publish/publish_failed —
// там publish уже идёт/упал, заголовок другой). Не канон, локальная семантика tab'а.
const PRE_PUBLISH_RUN_STATUSES = ['created', 'running', 'waiting_gate', 'human_takeover'] as const;

type CubeTone = 'is-success' | 'is-failed' | 'is-active' | 'is-muted' | 'is-default';

interface RepoCube {
  key: string;
  label: string;
  tone: CubeTone;
  icon: ReactNode;
  value: ReactNode;
  href?: string | null;
  /** Наблюдаемое состояние PR (бейдж под значением #N). */
  stateLabel?: string | null;
  stateTone?: string;
}

export interface PublishPipelineProps {
  run: RunLike | null;
  repositories: RunRepositoryLike[];
  publishPhaseVisible: boolean;
  visible?: boolean;
  retryPublishLoading: boolean;
  onRetryPublish: () => void;
}

function stageTone(status: string | null | undefined): CubeTone {
  if (status === 'succeeded') return 'is-success';
  if (status === 'failed') return 'is-failed';
  if (status === 'running') return 'is-active';
  // pending ≠ in-progress: не начатая стадия не «крутится» (спиннер рисуется только
  // для is-active) — нейтральный muted со статичной иконкой, как у неприменимой стадии.
  if (status === 'pending' || status === 'skipped') return 'is-muted';
  return 'is-default';
}

/**
 * Шаг сбоя публикации конкретного репозитория: стадии идут commit → push → create_pr,
 * упавшая — первая со статусом failed (у репо мультирепо-рана точки сбоя различаются
 * по попыткам, run-level publish_error_step — только последняя из них).
 */
function repoPublishErrorStep(repository: RunRepositoryLike): string | null {
  if (repository.publish_status === 'failed') return 'commit';
  if (repository.push_status === 'failed') return 'push';
  if (repository.pr_status === 'failed') return 'create_pr';
  return null;
}

function toneIcon(tone: CubeTone, stageKey: string): ReactNode {
  if (tone === 'is-active') return <LoadingOutlined />;
  if (tone === 'is-success') return <CheckCircleOutlined />;
  if (tone === 'is-failed') return <CloseCircleOutlined />;
  if (tone === 'is-muted') return <MinusCircleOutlined />;
  if (stageKey === 'pr') return <BranchesOutlined />;
  return <SyncOutlined />;
}

/**
 * Живой статус PR репо-строки из pr-states: бейдж под #N в pr-кубике.
 * Нет строки состояния (поллинг не активен/ещё не пришёл) → без бейджа;
 * merged приоритетнее closed (мёрдж закрывает PR).
 */
function prStateBadge(
  state: RunPrStateLike | undefined,
  t: TFunction,
): { label: string; tone: string } | null {
  if (!state) {
    return null;
  }
  if (state.unavailable) {
    return { label: t('runInfo.prStateUnavailable'), tone: 'is-unavailable' };
  }
  if (state.merged) {
    return { label: t('runInfo.prMerged'), tone: 'is-merged' };
  }
  if (state.closed) {
    return { label: t('runInfo.prClosed'), tone: 'is-closed' };
  }
  return { label: t('runInfo.prOpen'), tone: 'is-open' };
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
  if (run.status === 'awaiting_merge') {
    return t('runInfo.publishAwaitingMerge');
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
  repositories,
  publishPhaseVisible,
  visible = true,
  retryPublishLoading,
  onRetryPublish,
}: PublishPipelineProps): JSX.Element {
  const { t } = useTranslation();
  const isPrMode = run?.publish_mode === 'pr';
  const { prStates } = usePrStates({
    runId: run?.run_id,
    enabled: visible && isPrMode && (publishPhaseVisible || repositories.some((repo) => Boolean(repo.pr_url))),
    repeat: run?.status === 'awaiting_merge',
  });
  const prStateByAlias = new Map(prStates.map((state) => [String(state.alias || ''), state]));
  const publishAudit = useAuditEvents({
    runId: run?.run_id,
    autoRefresh: run?.status === 'waiting_publish' || run?.status === 'awaiting_merge',
    enabled: visible,
    refreshIntervalMs: 2000,
  });
  const publishEvents = publishAudit.events.filter((event) => event.event_type?.startsWith('publish_'));

  // Подсказка по коду ошибки publish-фазы: direct-push-коды — только в direct-push-режиме,
  // PR_CLOSED_WITHOUT_MERGE (PR закрыт без мёрджа) — в PR-режиме, где доступен retry
  const errorCodeHint = run?.publish_mode === 'direct_push'
    ? DIRECT_PUSH_ERROR_HINTS[run?.error_code ?? ''] || null
    : (isPrMode ? PUBLISH_ERROR_HINTS[run?.error_code ?? ''] || null : null);

  const repoCubes = (repository: RunRepositoryLike): RepoCube[] => {
    // До входа в publish-фазу (publishPhaseVisible=false) пер-репо статусы PENDING
    // не должны «крутиться» кубиками: статус для тона считаем null (нейтральный
    // тон, статичная иконка) — тот же гейт, что был у stage-карточек в v2.
    const phaseStatus = (status: string | null | undefined): string | null =>
      publishPhaseVisible ? status ?? null : null;
    // Стадия PR, не применимая к publish-режиму рана, не «крутится» (pending ≠ in-progress,
    // если стадия никогда не выполнится): не-PR — без pull request. Пуш work-ветки не
    // показываем: в PR-режите он имплицитен в открытом PR, ошибки пуша видны в шаге ошибки.
    const commitTone: CubeTone = stageTone(phaseStatus(repository.publish_status));
    const prTone: CubeTone = isPrMode
      ? stageTone(phaseStatus(repository.pr_status))
      : 'is-muted';
    // Наблюдение PR остаётся доступным в итоговой стадии публикации.
    const observed = prStateByAlias.get(String(repository.alias || ''));
    const prBadge = prStateBadge(observed
      && (observed.pr_url ?? null) === (repository.pr_url ?? null)
      && (observed.pr_number ?? null) === (repository.pr_number ?? null)
      ? observed : undefined, t);
    return [
      {
        key: 'commit',
        label: t('runInfo.stageCommit'),
        tone: commitTone,
        icon: toneIcon(commitTone, 'commit'),
        value: shortSha(repository.publish_commit_sha) || '—',
      },
      {
        key: 'pr',
        label: t('runInfo.stagePr'),
        tone: prTone,
        icon: toneIcon(prTone, 'pr'),
        value: repository.pr_number ? `#${repository.pr_number}` : '—',
        href: repository.pr_url || null,
        stateLabel: prBadge?.label ?? null,
        stateTone: prBadge?.tone,
      },
    ];
  };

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
          <Col xs={24} md={12}>
            <div className="publish-meta-card">
              <Text className="publish-meta-label">{t('runInfo.workBranch')}</Text>
              <div className="publish-meta-value mono">{run?.work_branch || '—'}</div>
            </div>
          </Col>
        </Row>
      </Card>

      <div className="publish-repo-rows">
        {repositories.map((repository) => (
          <div className="publish-repo-row" key={String(repository.alias || '')}>
            <div className="publish-repo-chip">
              <div className="publish-repo-chip-alias" title={repository.repo_url || repository.alias}>
                {repository.alias || '—'}
              </div>
              <div className="publish-repo-chip-branch" title={repository.target_branch || undefined}>
                {repository.target_branch || '—'}
              </div>
            </div>
            {repoCubes(repository).map((cube) => {
              const head = (
                <div className="publish-cube-head">
                  <span className="publish-cube-icon">{cube.icon}</span>
                  <span className="publish-cube-label">{cube.label}</span>
                </div>
              );
              const body = (
                <>
                  {head}
                  <div className="publish-cube-value">{cube.value}</div>
                  {cube.stateLabel ? (
                    <div className={`publish-cube-pr-state ${cube.stateTone || ''}`}>{cube.stateLabel}</div>
                  ) : null}
                </>
              );
              return cube.href ? (
                <a className={`publish-cube ${cube.tone}`} href={cube.href} target="_blank" rel="noreferrer" key={cube.key}>
                  {body}
                </a>
              ) : (
                <div className={`publish-cube ${cube.tone}`} key={cube.key}>
                  {body}
                </div>
              );
            })}
          </div>
        ))}
      </div>

      {(run?.publish_error_step || run?.error_message) && (
        <Card size="small" className="publish-error-card">
          <Space direction="vertical" size={6} style={{ width: '100%' }}>
            <Text strong className="publish-error-title">{t('runInfo.publishDiagnostics')}</Text>
            <Text>
              <Text strong>{t('runInfo.step')}</Text> {run?.publish_error_step || '—'}
            </Text>
            {errorCodeHint && (
              <Text type="warning">{errorCodeHint}</Text>
            )}
            <pre className="code-block publish-error-message">{run?.error_message || t('runInfo.noErrorMessage')}</pre>
          </Space>
        </Card>
      )}

      <Collapse
        size="small"
        items={[
          {
            key: 'publication-log',
            label: t('runInfo.publicationLog'),
            children: (
              <Space direction="vertical" size={8} style={{ width: '100%' }}>
                {publishEvents.length === 0 && !publishAudit.loading && (
                  <Empty description={t('runInfo.noPublicationEvents')} />
                )}
                {publishEvents.map((event) => (
                  <div key={event.event_id} className="publish-meta-card">
                    <Space wrap>
                      <Text strong>{event.event_type}</Text>
                      <Text type="secondary">{event.event_time ? new Date(event.event_time).toLocaleString() : '—'}</Text>
                    </Space>
                    {event.payload && Object.keys(event.payload).length > 0 && (
                      <pre className="code-block publish-error-message">{JSON.stringify(event.payload, null, 2)}</pre>
                    )}
                  </div>
                ))}
                {publishAudit.hasMore && (
                  <Button loading={publishAudit.loading} onClick={() => { void publishAudit.fetchMore(publishAudit.nextCursor); }}>
                    {t('common.loadMore')}
                  </Button>
                )}
              </Space>
            ),
          },
          {
            key: 'technical',
            label: t('runInfo.technicalDetails'),
            children: (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                <Descriptions bordered size="small" column={1}>
                  <Descriptions.Item label={t('runInfo.workBranch')}>{run?.work_branch || '—'}</Descriptions.Item>
                  <Descriptions.Item label={t('runInfo.publishMode')}>
                    {run?.publish_mode || '—'}
                  </Descriptions.Item>
                  <Descriptions.Item label={t('runInfo.publishErrorStep')}>{run?.publish_error_step || '—'}</Descriptions.Item>
                </Descriptions>
                {/* Параметры публикации per-repo: у репозиториев мультирепо-рана они различаются
                    (своя ветка/SHA/PR), поэтому каждое репо — отдельный блок */}
                {repositories.map((repository) => (
                  <Descriptions
                    bordered
                    size="small"
                    column={1}
                    key={String(repository.alias || '')}
                    title={repository.alias || '—'}
                  >
                    <Descriptions.Item label={t('runInfo.repository')}>
                      {repository.repo_url || repository.alias || '—'}
                    </Descriptions.Item>
                    <Descriptions.Item label={t('runInfo.targetBranch')}>{repository.target_branch || '—'}</Descriptions.Item>
                    <Descriptions.Item label={t('runInfo.finalCommitSha')}>{repository.publish_commit_sha || '—'}</Descriptions.Item>
                    <Descriptions.Item label={t('runInfo.prUrl')}>
                      {repository.pr_url ? (
                        <a href={repository.pr_url} target="_blank" rel="noreferrer">{repository.pr_url}</a>
                      ) : '—'}
                    </Descriptions.Item>
                    <Descriptions.Item label={t('runInfo.prNumber')}>{repository.pr_number ?? '—'}</Descriptions.Item>
                    {repoPublishErrorStep(repository) && (
                      <Descriptions.Item label={t('runInfo.publishErrorStep')}>
                        {repoPublishErrorStep(repository)}
                      </Descriptions.Item>
                    )}
                  </Descriptions>
                ))}
              </Space>
            ),
          },
        ]}
      />
    </div>
  );
}
