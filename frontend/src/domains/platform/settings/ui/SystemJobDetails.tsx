import { useState } from 'react';
import { Alert, Button, Card, Descriptions, Divider, Drawer, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { Link, useSearchParams } from 'react-router-dom';
import { useWorkspaceCleanup } from '../hooks/useWorkspaceCleanup';
import { schedulerParameters, type JobObservationState, type JobParameter, type SchedulerExecution,
  type SchedulerSchedule, type SystemJobRow, type SystemJobTiming } from '../model/systemJobs';
import { DeliveryHistory, formatJobDuration, formatJobTime, JobTarget, SchedulerStateTag } from './SchedulerHistorySection';
import { formatTiming, jobName, workerName } from './jobDisplay';

const schedulerStates = ['SCHEDULED', 'RUNNING', 'DEFERRED', 'FAILED', 'OFFLINE'] as const;

export function JobObservationTag({ state }: { state: JobObservationState }) {
  const { t } = useTranslation();
  const schedulerState = schedulerStates.find((value) => value === state);
  if (schedulerState) return <SchedulerStateTag state={schedulerState} />;
  return <Tag color={['unavailable', 'timingUnavailable', 'notObserved', 'unregistered'].includes(state) ? 'warning' : 'default'}>
    {t(`settingsPage.jobs.observation.${state}`)}
  </Tag>;
}

function Parameters({ parameters, role, currentValues }: {
  parameters: JobParameter[]; role: string; currentValues?: Record<string, number>;
}) {
  const { t } = useTranslation();
  const [params] = useSearchParams();
  const maintenanceLink = (focus: string) => {
    const next = new URLSearchParams(params);
    next.set('section', 'cleanup-metrics');
    next.set('focus', focus);
    next.delete('job');
    next.delete('view');
    next.delete('worker');
    return next.toString();
  };
  return <Space direction="vertical" size={12} style={{ width: '100%' }}>
    {parameters.map((parameter) => <Card key={parameter.property ?? parameter.label} size="small"
      title={t(`settingsPage.jobs.parameters.${parameter.label}`)} extra={<Tag>{t(`settingsPage.jobs.sources.${parameter.source}`)}</Tag>}>
      <Descriptions size="small" column={1}>
        {parameter.property && <Descriptions.Item label={t('settingsPage.jobs.property')}>
          <Typography.Text code copyable>{parameter.property}</Typography.Text>
        </Descriptions.Item>}
        {parameter.env && <Descriptions.Item label="ENV"><Typography.Text code copyable>{parameter.env}</Typography.Text></Descriptions.Item>}
        <Descriptions.Item label={t('settingsPage.jobs.defaultValue')}>
          {parameter.defaultValue === 'jvmZone' ? t('settingsPage.jobs.jvmZone') : parameter.defaultValue}
          {parameter.unit && ' · ' + t(`settingsPage.jobs.units.${parameter.unit}`)}
        </Descriptions.Item>
        {parameter.property && currentValues?.[parameter.property] != null && (
          <Descriptions.Item label={t('settingsPage.jobs.currentValue')}>
            {currentValues[parameter.property]}
            {parameter.unit && ' · ' + t(`settingsPage.jobs.units.${parameter.unit}`)}
          </Descriptions.Item>
        )}
        <Descriptions.Item label={t('settingsPage.jobs.configurationRole')}>{role}</Descriptions.Item>
      </Descriptions>
      {parameter.sharedWith && <Typography.Paragraph type="secondary">
        {t('settingsPage.jobs.sharedParameter', { name: jobName(parameter.sharedWith, t) })}
      </Typography.Paragraph>}
      {parameter.focus && <Link to={{ search: maintenanceLink(parameter.focus) }}>{t('settingsPage.jobs.openMaintenance')}</Link>}
      {!parameter.focus && <Typography.Text type="secondary">{t(`settingsPage.jobs.sourceHelp.${parameter.source}`)}</Typography.Text>}
    </Card>)}
  </Space>;
}

function SystemDataPruneParameters({ parameters, role }: { parameters: JobParameter[]; role: string }) {
  const { settings, settingsLoaded } = useWorkspaceCleanup(true);
  return <Parameters parameters={parameters} role={role} currentValues={settingsLoaded ? {
    'runtime.server_metric_retention_days': settings.server_metric_retention_days,
    'runtime.scheduler_history_retention_days': settings.scheduler_history_retention_days,
  } : undefined} />;
}

export function SchedulerParametersDrawer({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation();
  return <Drawer open onClose={onClose} title={t('settingsPage.jobs.schedulerSettings')} width="min(620px, 100vw)">
    <Typography.Paragraph>{t('settingsPage.jobs.schedulerMandatory')}</Typography.Paragraph>
    <Parameters parameters={schedulerParameters} role={t('settingsPage.jobs.scope.control-plane')} />
  </Drawer>;
}

function TimingDetails({ timing }: { timing: SystemJobTiming | null }) {
  const { t, i18n } = useTranslation();
  return <>
    {formatTiming(timing, new Intl.NumberFormat(i18n.resolvedLanguage), t)}
    {timing?.cron && <div><Typography.Text code>{timing.cron}</Typography.Text></div>}
    {timing?.initialDelayMillis != null && <div>{t('settingsPage.jobs.initialTiming', { seconds: timing.initialDelayMillis / 1000 })}</div>}
  </>;
}

function ExecutionDetails({ execution }: { execution: SchedulerExecution | null }) {
  const { t, i18n } = useTranslation();
  const locale = i18n.resolvedLanguage;
  if (!execution) return <>—</>;
  return <Space direction="vertical" size={2}>
    <SchedulerStateTag state={execution.state} />
    <Typography.Text copyable>{execution.task.invocationId}</Typography.Text>
    {execution.result?.code && <Typography.Text>{execution.result.code}</Typography.Text>}
    <Typography.Text type="secondary">{t('settingsPage.jobs.startedAt')} · {formatJobTime(execution.startedAt, locale)}</Typography.Text>
    <Typography.Text type="secondary">{t('settingsPage.jobs.duration')} · {formatJobDuration(execution.startedAt, execution.finishedAt, locale, t)}</Typography.Text>
    <Typography.Text type="secondary">{formatJobTime(execution.finishedAt, locale)}</Typography.Text>
    {execution.result?.summary && <Typography.Text type="secondary">{t('settingsPage.jobs.counters', execution.result.summary)}</Typography.Text>}
  </Space>;
}

function SchedulerInstance({ entry, onHistory, onDeliveries, onWorker }: {
  entry: SchedulerSchedule;
  onHistory: (job: string, worker?: string) => void;
  onDeliveries: (id: string) => void;
  onWorker?: (worker: string) => void;
}) {
  const { t, i18n } = useTranslation();
  const locale = i18n.resolvedLanguage;
  const delivery = entry.latestDelivery;
  const targetWorker = entry.workerId;
  const invocationId = entry.currentExecution?.task.invocationId ?? entry.lastExecution?.task.invocationId ?? delivery?.invocationId;
  return <Card size="small" title={<JobTarget target={{ kind: entry.targetKind, workerId: entry.workerId, incarnationId: entry.incarnationId }} />}>
    <Descriptions column={1} size="small">
      <Descriptions.Item label={t('settingsPage.jobs.instance')}><Typography.Text copyable>{entry.instanceId}</Typography.Text></Descriptions.Item>
      <Descriptions.Item label={t('settingsPage.jobs.frequency')}><TimingDetails timing={entry.timing} /></Descriptions.Item>
      <Descriptions.Item label={t('settingsPage.jobs.jobState')}><SchedulerStateTag state={entry.status} /></Descriptions.Item>
      <Descriptions.Item label={t('settingsPage.jobs.nextDue')}>
        {formatJobTime(entry.nextExecution, locale)}
        {entry.overdueMillis > 0 && <Typography.Text type="warning">{' · ' + t('settingsPage.jobs.overdue', { seconds: Math.ceil(entry.overdueMillis / 1000) })}</Typography.Text>}
      </Descriptions.Item>
      <Descriptions.Item label={t('settingsPage.jobs.planner')}>{entry.pickedBy ?? '—'}</Descriptions.Item>
      <Descriptions.Item label={t('settingsPage.jobs.picked')}>{t(entry.picked ? 'common.yes' : 'common.no')}</Descriptions.Item>
      <Descriptions.Item label={t('settingsPage.jobs.currentExecution')}><ExecutionDetails execution={entry.currentExecution} /></Descriptions.Item>
      <Descriptions.Item label={t('settingsPage.jobs.lastResult')}><ExecutionDetails execution={entry.lastExecution} /></Descriptions.Item>
      <Descriptions.Item label={t('settingsPage.jobs.lastSuccess')}>{formatJobTime(entry.lastSuccess, locale)}</Descriptions.Item>
      <Descriptions.Item label={t('settingsPage.jobs.lastFailure')}>{formatJobTime(entry.lastFailure, locale)}</Descriptions.Item>
      <Descriptions.Item label={t('settingsPage.jobs.consecutiveFailures')}>{entry.consecutiveFailures ?? '—'}</Descriptions.Item>
      <Descriptions.Item label={t('settingsPage.jobs.deliveryState')}>{delivery ? <Space direction="vertical" size={2}>
        <Space><SchedulerStateTag state={delivery.outcome} />{delivery.httpStatus != null && <Typography.Text>HTTP {delivery.httpStatus}</Typography.Text>}</Space>
        {delivery.errorCode && <Typography.Text>{delivery.errorCode}</Typography.Text>}
        <Typography.Text type="secondary">{formatJobTime(delivery.sentAt, locale)}</Typography.Text>
        {delivery.outcome === 'ACCEPTED' && <Typography.Text type="secondary">{t('settingsPage.jobs.acceptedHelp')}</Typography.Text>}
      </Space> : '—'}</Descriptions.Item>
    </Descriptions>
    <Space wrap>
      <Button onClick={() => onHistory(entry.jobName, entry.workerId ?? undefined)}>{t('settingsPage.jobs.history')}</Button>
      {onWorker && targetWorker && <Button onClick={() => onWorker(targetWorker)}>{t('settingsPage.jobs.openWorkerScope')}</Button>}
      {invocationId && <Button onClick={() => onDeliveries(invocationId)}>{t('settingsPage.jobs.viewAttempts')}</Button>}
    </Space>
  </Card>;
}

export function SystemJobDetails({ job, workerId, onClose, onHistory, onWorker }: {
  job: SystemJobRow; workerId?: string; onClose: () => void;
  onHistory: (job: string, worker?: string) => void;
  onWorker?: (worker: string) => void;
}) {
  const { t } = useTranslation();
  const [deliveryId, setDeliveryId] = useState<string>();
  const [commonParameters, setCommonParameters] = useState(false);
  const JobParameters = job.id === 'system-data-prune' ? SystemDataPruneParameters : Parameters;
  return <Drawer open onClose={onClose} title={jobName(job.id, t)} width="min(680px, 100vw)">
    <Typography.Paragraph type="secondary" copyable>{job.id}</Typography.Paragraph>
    {job.group !== 'unknown' && <Typography.Paragraph>{t(`settingsPage.jobs.entries.${job.id}.description`)}</Typography.Paragraph>}
    <Space wrap>
      <Tag>{t(`settingsPage.jobs.scope.${job.scope}`)}</Tag>
      <Tag>{t(`settingsPage.jobs.mechanism.${job.mechanism}`)}</Tag>
      {job.states.map((state) => <JobObservationTag key={state} state={state} />)}
    </Space>
    <Divider orientation="left">{t('settingsPage.jobs.frequency')}</Divider>
    <Space direction="vertical" size={12} style={{ width: '100%' }}>
      {job.schedulerEntries.map((entry) => <SchedulerInstance key={entry.instanceId} entry={entry} onHistory={onHistory} onDeliveries={setDeliveryId} onWorker={workerId ? undefined : onWorker} />)}
      {job.localEntries.map((entry) => <Card key={entry.workerId ?? entry.source} size="small"
        title={entry.workerId ? workerName(entry.workerId, t) : t('settingsPage.jobs.scope.current-process')}>
        {entry.incarnationId && <Typography.Paragraph copyable>{entry.incarnationId}</Typography.Paragraph>}
        <TimingDetails timing={entry.timing} />
      </Card>)}
      {job.mechanism === 'local' ? <Alert type="info" message={t('settingsPage.jobs.noLocalHistory')} />
        : <Button onClick={() => onHistory(job.id, job.scope === 'worker' ? workerId : undefined)}>{t('settingsPage.jobs.history')}</Button>}
    </Space>
    <Divider orientation="left">{t('settingsPage.jobs.configuration')}</Divider>
    {job.parameters.length ? <JobParameters parameters={job.parameters}
      role={t(job.mechanism === 'scheduler' ? 'settingsPage.jobs.scope.control-plane' : 'settingsPage.jobs.scope.worker')} />
      : <Typography.Paragraph>{t('settingsPage.jobs.unknownConfiguration')}</Typography.Paragraph>}
    {job.mechanism === 'scheduler' && <Button style={{ marginTop: 16 }} onClick={() => setCommonParameters(true)}>
      {t('settingsPage.jobs.schedulerSettings')}
    </Button>}
    {job.id === 'workspace-cleanup-queue' && <Typography.Paragraph style={{ marginTop: 12 }}>{t('settingsPage.jobs.cleanupMandatory')}</Typography.Paragraph>}
    {job.id === 'assistant-chat-expiry' && <Typography.Paragraph style={{ marginTop: 12 }}>{t('settingsPage.jobs.chatRetentionHelp')}</Typography.Paragraph>}
    {deliveryId && <DeliveryHistory key={deliveryId} invocationId={deliveryId} onClose={() => setDeliveryId(undefined)} />}
    {commonParameters && <SchedulerParametersDrawer onClose={() => setCommonParameters(false)} />}
  </Drawer>;
}
