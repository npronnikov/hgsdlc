import type { TFunction } from 'i18next';
import type { SystemJobTiming } from '../model/systemJobs';

export function formatTiming(timing: SystemJobTiming | null | undefined, numbers: Intl.NumberFormat, t: TFunction): string {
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

export function jobName(id: string, t: TFunction): string {
  return t(`settingsPage.jobs.entries.${id}.name`, { defaultValue: id });
}
export function workerName(id: string, t: TFunction): string {
  return id === 'worker_solo' ? t('settingsPage.serverState.workerSolo') : id;
}
