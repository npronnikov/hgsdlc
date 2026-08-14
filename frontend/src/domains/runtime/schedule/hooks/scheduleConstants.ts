/**
 * scheduleConstants — чистые константы и хелперы расписаний.
 *
 * Вынесены из god-хука useSchedule, чтобы их могли импортировать sibling-хуки
 * (useScheduleForm/useScheduleList) без циклической зависимости на композитор.
 * Все функции чистые, без зависимостей от state/form.
 */

import type { TFunction } from 'i18next';
import {
  projectRepositories,
  repositoryAliases,
  type PipelineProject,
} from '@domains/project/pipeline';
import type { NamedOption } from '../model';

const DEFAULT_TIMEZONE = Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';

export const EDITING_FLOW_SENTINEL = '__current_schedule_flow__';
export const SCHEDULE_DEFAULT_TIMEZONE = DEFAULT_TIMEZONE;

export function scheduleStatusOptions(t: TFunction): NamedOption[] {
  return [
    { value: 'active', label: t('schedule.statusActive') },
    { value: 'paused', label: t('schedule.statusPaused') },
  ];
}

export function overlapLabels(t: TFunction): Record<string, string> {
  return {
    skip: t('schedule.overlapSkip'),
    queue_one: t('schedule.overlapQueue'),
    start_anyway: t('schedule.overlapStartAnyway'),
  };
}

export function gateModeLabels(t: TFunction): Record<string, string> {
  return {
    skip_all_gates: t('schedule.gateSkipAll'),
    require_all_gates: t('schedule.gateRequireAll'),
    require_po_gates_only: t('schedule.gateRequirePo'),
  };
}

export function statusColor(status: string | undefined): string {
  if (status === 'active') return 'processing';
  if (status === 'paused') return 'default';
  if (status === 'failed_to_create') return 'error';
  if (status === 'completed') return 'success';
  if (status === 'failed') return 'error';
  return 'default';
}

export function formatTimestamp(value: string | null | undefined): string {
  if (!value) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);
  return date.toLocaleString();
}

export function normalizeSearch(value: string): string {
  return String(value || '').trim().toLowerCase();
}

export function toRequestRowStatus(scheduleStatus: string | undefined): string {
  if (scheduleStatus === 'active') return 'published';
  if (scheduleStatus === 'paused') return 'pending_approval';
  return 'failed';
}

export function defaultBranchForProject(
  project: PipelineProject | null | undefined,
): string {
  return projectRepositories(project)[0]?.default_branch || 'main';
}

export function defaultRepositoryAliasesForFlow(
  project: PipelineProject | null | undefined,
): string[] {
  const aliases = repositoryAliases(project);
  return aliases.length === 0 ? [] : aliases;
}

export function parseEnvJson(rawEnvJson: string | undefined): Record<string, string> {
  if (!rawEnvJson) return {};
  try {
    const parsed = JSON.parse(rawEnvJson) as unknown;
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, string>) : {};
  } catch {
    return {};
  }
}
