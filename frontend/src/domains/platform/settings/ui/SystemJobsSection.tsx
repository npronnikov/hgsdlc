import { Alert, Table, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import { useSystemJobSchedules } from '../hooks/useSystemJobSchedules';
import { useWorkerSelection } from '../hooks/useWorkerSelection';
import { backgroundJobs, cleanupAndMetricJobs, type SystemJobTiming } from '../model/systemJobs';
import { WorkerTabs } from './WorkerTabs';

type Job = (typeof backgroundJobs)[number] | (typeof cleanupAndMetricJobs)[number];

export function SystemJobsSection({ cleanupAndMetrics = false }: { cleanupAndMetrics?: boolean }): JSX.Element {
  const { t, i18n } = useTranslation();
  const selection = useWorkerSelection(true);
  const { schedules, loading, failed } = useSystemJobSchedules(selection);
  const jobs: readonly Job[] = cleanupAndMetrics ? cleanupAndMetricJobs : backgroundJobs;
  const localTimings = new Map(schedules?.local.map(({ name, timing }) => [name, timing]));
  const workerTimings = new Map(schedules?.worker?.value.map(({ name, timing }) => [name, timing]));
  const workerUnavailable = !loading && selection.workerSelectionRequired && !schedules?.worker;
  const numbers = new Intl.NumberFormat(i18n.resolvedLanguage);

  const columns: ColumnsType<Job> = [
    {
      title: t('settingsPage.jobs.timer'),
      key: 'name',
      render: (_, { id }) => (
        <>
          <Typography.Text strong>{t(`settingsPage.jobs.entries.${id}.name`)}</Typography.Text>
          <br />
          <Typography.Text type="secondary">{id}</Typography.Text>
        </>
      ),
    },
    {
      title: t('settingsPage.jobs.behavior'),
      key: 'description',
      render: (_, { id }) => t(`settingsPage.jobs.entries.${id}.description`),
    },
    {
      title: t('settingsPage.jobs.frequency'),
      key: 'schedule',
      render: (_, { id }) => {
        const local = localTimings.get(id);
        const worker = workerTimings.get(id);
        const interval = formatTiming(worker ?? local, numbers, t);
        if (worker && local) {
          const apiInterval = formatTiming(local, numbers, t);
          if (apiInterval !== interval) {
            return <>
              {t('settingsPage.jobs.apiInterval', { interval: apiInterval })}
              <br />
              {t('settingsPage.jobs.workerInterval', { interval })}
            </>;
          }
        }
        return interval;
      },
    },
    {
      title: t('settingsPage.jobs.execution'),
      key: 'execution',
      render: (_, { location }) => t(`settingsPage.jobs.locations.${location}`),
    },
  ];

  return (
    <section>
      {cleanupAndMetrics && <Typography.Title level={3}>{t('settingsPage.jobs.activeSchedules')}</Typography.Title>}
      {selection.workerSelectionRequired && <WorkerTabs selection={selection} showOverview={false} />}
      {failed && <Alert type="error" message={t('settingsPage.jobs.loadFailed')} />}
      {!failed && workerUnavailable && selection.selectedWorker && (
        <Alert type="warning" message={t('settingsPage.jobs.workerUnavailable')} />
      )}
      {!selection.workerSelectionRequired && selection.workerDiscoveryFailed && (
        <Alert type="warning" message={t('settingsPage.serverState.workersFailed')} />
      )}
      <Table<Job>
        size="small"
        rowKey="id"
        columns={columns}
        dataSource={jobs}
        loading={loading}
        pagination={false}
        scroll={{ x: 760 }}
      />
    </section>
  );
}

function formatTiming(timing: SystemJobTiming | null | undefined, numbers: Intl.NumberFormat, t: TFunction): string {
  if (timing?.cron) {
    const [, minute, hour] = /^0 (\d{1,2}) (\d{1,2}|\*) \* \* \*$/.exec(timing.cron) ?? [];
    let schedule = timing.cron;
    if (minute && hour) {
      const paddedMinute = minute.padStart(2, '0');
      schedule = hour === '*'
        ? t('settingsPage.jobs.hourly', { minute: paddedMinute })
        : t('settingsPage.jobs.daily', { time: `${hour.padStart(2, '0')}:${paddedMinute}` });
    }
    return timing.zone ? `${schedule} (${timing.zone})` : schedule;
  }
  if (timing?.intervalMillis == null) return t('settingsPage.jobs.scheduleUnavailable');
  const interval = numbers.format(timing.intervalMillis / 1000);
  return t(timing.fixedRate ? 'settingsPage.jobs.fixedRate' : 'settingsPage.jobs.fixedDelay', { interval });
}
