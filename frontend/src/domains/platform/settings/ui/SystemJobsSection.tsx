import { useState } from 'react';
import { Alert, Button, Input, Select, Space, Table, Tabs, Tag, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import { Link, useSearchParams } from 'react-router-dom';
import { useSystemJobSchedules } from '../hooks/useSystemJobSchedules';
import { useWorkerSelection, type WorkerSelection } from '../hooks/useWorkerSelection';
import {
  isJobIssue, observeSystemJobs, retiredSchedulerJobs, systemJobGroups,
  type JobParameterSource, type SystemJobGroup, type SystemJobRow, type SystemJobScope,
} from '../model/systemJobs';
import { SchedulerHistorySection } from './SchedulerHistorySection';
import { formatTiming, jobName, workerName } from './jobDisplay';
import { JobObservationTag, SchedulerParametersDrawer, SystemJobDetails } from './SystemJobDetails';

const parameterSources: JobParameterSource[] = ['ui', 'deployment', 'database', 'fixed'];

export function SystemJobsSection({ workerSelection }: { workerSelection?: WorkerSelection }): JSX.Element {
  const { t, i18n } = useTranslation();
  const [params, setParams] = useSearchParams();
  const directory = useWorkerSelection(!workerSelection);
  const selection = workerSelection ?? directory;
  const [controlPlane, setControlPlane] = useState(false);
  const [localView, setLocalView] = useState('catalog');
  const [localJob, setLocalJob] = useState<string>();
  const [detailKey, setDetailKey] = useState<string>();
  const [localHistoryJob, setLocalHistoryJob] = useState<string>();
  const [group, setGroup] = useState<SystemJobGroup>();
  const [source, setSource] = useState<JobParameterSource>();
  const [issuesOnly, setIssuesOnly] = useState(false);
  const [search, setSearch] = useState('');
  const [showParameters, setShowParameters] = useState(false);
  const workerId = workerSelection ? selection.selectedWorker?.worker_id : params.get('worker') ?? undefined;
  const selectedWorker = selection.workers.find((worker) => worker.worker_id === workerId);
  const scope: SystemJobScope = workerId ? { kind: 'worker', workerId } : { kind: controlPlane ? 'control-plane' : 'all' };
  const jobId = workerSelection ? localJob : params.get('job') ?? undefined;
  const view = workerSelection ? localView
    : params.get('view') === 'history' || (jobId && retiredSchedulerJobs.includes(jobId)) ? 'history' : 'catalog';
  const { schedules, lastSchedulerEntries, loading, failed } = useSystemJobSchedules(selectedWorker, view === 'catalog');
  const scheduler = schedules?.scheduler;
  const rows = observeSystemJobs(schedules, scope, loading);
  const visibleRows = rows.filter((row) => (!group || row.group === group)
    && (!source || row.parameters.some((parameter) => parameter.source === source))
    && (!issuesOnly || isJobIssue(row))
    && (!search || (jobName(row.id, t) + ' ' + row.id).toLocaleLowerCase().includes(search.toLocaleLowerCase())));
  const selectedJob = rows.find((row) => row.id === jobId && row.key === detailKey) ?? rows.find((row) => row.id === jobId);
  const numbers = new Intl.NumberFormat(i18n.resolvedLanguage);
  const updateRoute = (update: Record<string, string | undefined>) => {
    const next = new URLSearchParams(params);
    for (const [key, value] of Object.entries(update)) {
      if (value) next.set(key, value);
      else next.delete(key);
    }
    setParams(next);
  };
  const showJob = (row?: SystemJobRow) => {
    setDetailKey(row?.key);
    if (workerSelection) setLocalJob(row?.id);
    else updateRoute({ job: row?.id, view: undefined });
  };
  const showHistory = (job?: string, worker?: string) => {
    if (workerSelection) {
      setLocalHistoryJob(job);
      setLocalJob(undefined);
      setLocalView('history');
    } else updateRoute({ view: 'history', job, worker });
  };
  const changeView = (value: string) => {
    if (workerSelection) {
      setLocalView(value);
      setLocalJob(undefined);
      setLocalHistoryJob(undefined);
    } else if (value === 'history') showHistory(undefined, workerId);
    else updateRoute({ view: undefined, job: undefined });
  };
  const changeScope = (value: string) => {
    setControlPlane(value === 'control-plane');
    updateRoute({ worker: value.startsWith('worker:') ? value.slice('worker:'.length) : undefined, job: undefined });
  };
  const scopeValue = workerId ? 'worker:' + workerId : scope.kind;
  const workerOptions = [...new Set([...selection.workers.map((worker) => worker.worker_id), ...(workerId ? [workerId] : [])])];
  // History can include completed jobs and retired workers that have no active schedule.
  const historyJob = workerSelection ? localHistoryJob : jobId;
  const workerUnavailable = workerId && !loading && !schedules?.worker;
  const catalogLink = new URLSearchParams(params);
  catalogLink.set('section', 'background-jobs');
  catalogLink.delete('job');
  catalogLink.delete('view');
  catalogLink.delete('focus');
  if (workerId) catalogLink.set('worker', workerId);

  const columns: ColumnsType<SystemJobRow> = [
    { title: t('settingsPage.jobs.timer'), key: 'name', width: 220, render: (_, row) => <>
      <Button type="link" className="system-jobs-name" onClick={() => showJob(row)}>{jobName(row.id, t)}</Button>
      <Typography.Text type="secondary" className="system-jobs-id">{row.id}</Typography.Text>
    </> },
    { title: t('settingsPage.jobs.execution'), key: 'mechanism', width: 175, render: (_, row) => <>
      <div>{t(`settingsPage.jobs.scope.${row.scope}`)}</div>
      <Typography.Text type="secondary">{t(`settingsPage.jobs.mechanism.${row.mechanism}`)}</Typography.Text>
      {row.scope === 'worker' && row.mechanism === 'scheduler' && <div>
        <Typography.Text type="secondary">{t('settingsPage.jobs.instanceCount', { count: row.schedulerEntries.length })}</Typography.Text>
      </div>}
    </> },
    { title: t('settingsPage.jobs.frequency'), key: 'timing', width: 175, render: (_, row) => {
      const observed = row.mechanism === 'scheduler' ? row.schedulerEntries : row.localEntries;
      const timings = [...new Set(observed.map((entry) => formatTiming(entry.timing, numbers, t)))];
      if (timings.length > 1) return <Button type="link" size="small" onClick={() => showJob(row)}>{t('settingsPage.jobs.differentTimings')}</Button>;
      if (timings.length === 1) return <>
        {timings[0]}
        {row.localEntries.some((entry) => entry.source === 'current-process') && <div>
          <Typography.Text type="secondary">{t('settingsPage.jobs.scope.current-process')}</Typography.Text>
        </div>}
      </>;
      const period = row.parameters.find((parameter) => parameter.label === 'period');
      return period ? <Typography.Text type="secondary">{t('settingsPage.jobs.defaultValue')} · {period.defaultValue} {period.unit && t(`settingsPage.jobs.units.${period.unit}`)}</Typography.Text> : '—';
    } },
    { title: t('settingsPage.jobs.jobState'), key: 'status', width: 175, render: (_, row) => <Space size={[2, 4]} wrap>
      {row.states.map((state) => <JobObservationTag key={state} state={state} />)}
      {row.schedulerEntries.some((entry) => entry.overdueMillis > 0) && <Tag color="warning">{t('settingsPage.jobs.overdueLabel')}</Tag>}
    </Space> },
    { title: t('settingsPage.jobs.configuration'), key: 'source', width: 160, render: (_, row) => {
      const sources = [...new Set(row.parameters.map((parameter) => parameter.source))];
      return sources.length ? sources.map((value) => <div key={value}>{t(`settingsPage.jobs.sources.${value}`)}</div>) : <>{t('settingsPage.jobs.unknownConfiguration')}</>;
    } },
  ];

  const catalog = <>
    <Space align="center" wrap className="system-jobs-health">
      <Typography.Text strong>{t('settingsPage.jobs.schedulerPlanner')}</Typography.Text>
      <Tag color={scheduler?.running && scheduler.databaseAvailable ? 'success' : scheduler ? 'error' : 'default'}>
        {t(scheduler?.running && scheduler.databaseAvailable ? 'settingsPage.jobs.schedulerRunning'
          : scheduler || failed ? 'settingsPage.jobs.schedulerUnavailable'
            : loading ? 'settingsPage.jobs.observation.loading' : 'settingsPage.jobs.observation.disabled')}
      </Tag>
      {scheduler && <Typography.Text type="secondary">{t('settingsPage.jobs.lastStoreAccess', { time: scheduler.lastSuccessfulReadAt ? new Date(scheduler.lastSuccessfulReadAt).toLocaleString(i18n.resolvedLanguage) : '—' })}</Typography.Text>}
      <Button size="small" onClick={() => setShowParameters(true)}>{t('settingsPage.jobs.schedulerSettings')}</Button>
    </Space>
    {scheduler && !scheduler.databaseAvailable && <Alert type="error" message={t('settingsPage.jobs.schedulerStoreUnavailable')} />}
    {failed && <Alert type="error" message={t('settingsPage.jobs.loadFailed')} />}
    {!failed && workerUnavailable && <Alert type="warning" message={t('settingsPage.jobs.workerUnavailable')} />}
    {selection.workerDiscoveryFailed && <Alert type="warning" message={t('settingsPage.serverState.workersFailed')} />}
    <div className="system-jobs-filters">
      {!workerSelection && <Select aria-label={t('settingsPage.jobs.target')} value={scopeValue}
        options={[
          { value: 'all', label: t('settingsPage.jobs.allJobs') },
          { value: 'control-plane', label: t('settingsPage.jobs.controlPlane') },
          ...workerOptions.map((id) => ({ value: 'worker:' + id, label: workerName(id, t) })),
        ]} onChange={changeScope} />}
      <Select allowClear aria-label={t('settingsPage.jobs.groupFilter')} value={group} placeholder={t('settingsPage.jobs.allGroups')}
        options={systemJobGroups.map((value) => ({ value, label: t(`settingsPage.jobs.groups.${value}`) }))} onChange={setGroup} />
      <Select aria-label={t('settingsPage.jobs.jobState')} value={issuesOnly ? 'issues' : 'all'} options={[
        { value: 'all', label: t('settingsPage.jobs.allStates') }, { value: 'issues', label: t('settingsPage.jobs.issues') },
      ]} onChange={(value) => setIssuesOnly(value === 'issues')} />
      <Select allowClear aria-label={t('settingsPage.jobs.configuration')} value={source} placeholder={t('settingsPage.jobs.allSources')}
        options={parameterSources.map((value) => ({ value, label: t(`settingsPage.jobs.sources.${value}`) }))} onChange={setSource} />
      <Input allowClear value={search} onChange={(event) => setSearch(event.target.value)} aria-label={t('settingsPage.jobs.search')} placeholder={t('settingsPage.jobs.search')} />
    </div>
    {systemJobGroups.map((value) => {
      const groupRows = visibleRows.filter((row) => row.group === value);
      return groupRows.length > 0 && <section key={value} className="system-jobs-group" aria-label={t(`settingsPage.jobs.groups.${value}`)}>
        <Typography.Title level={5}>{t(`settingsPage.jobs.groups.${value}`)}</Typography.Title>
        <Table size="small" rowKey="key" columns={columns} dataSource={groupRows} loading={loading}
          pagination={false} scroll={{ x: 880 }} />
      </section>;
    })}
    {visibleRows.length === 0 && <Typography.Text type="secondary">{t('settingsPage.jobs.noMatchingJobs')}</Typography.Text>}
    {jobId && (selectedJob ? <SystemJobDetails key={selectedJob.key + '/' + (workerId ?? '')} job={selectedJob}
      workerId={workerId} onClose={() => showJob()} onHistory={showHistory}
      onWorker={workerSelection ? undefined : (worker) => updateRoute({ worker, job: selectedJob.id, view: undefined })} />
      : !loading && <Alert type="info" message={t('settingsPage.jobs.unknownJob', { id: jobId })} closable onClose={() => showJob()} />)}
    {showParameters && <SchedulerParametersDrawer onClose={() => setShowParameters(false)} />}
  </>;

  return (
    <section className="system-jobs-section">
      {workerSelection && workerId && <Link to={{ search: catalogLink.toString() }}>{t('settingsPage.jobs.openCatalog')}</Link>}
      <Tabs size="small" activeKey={view} onChange={changeView} destroyOnHidden items={[
        { key: 'catalog', label: t('settingsPage.jobs.catalog'), children: view === 'catalog' ? catalog : null },
        { key: 'history', label: t('settingsPage.jobs.history'), children: view === 'history'
          ? <SchedulerHistorySection key={historyJob + '/' + (workerId ?? '')} schedules={lastSchedulerEntries}
            workerIds={workerOptions} initialJob={historyJob} initialWorker={workerId} fixedWorker={Boolean(workerSelection)} />
          : null },
      ]} />
    </section>
  );
}
