/**
 * ScheduleDetailSection — read-only панель деталей одного расписания.
 *
 * В frontend/src/pages/Schedule.jsx (1103 строки) отдельного detail-вью нет: таблица
 * раскрыта инлайн-колонками, а форма редактирования живёт в Modal. Этот файл оставлен
 * как extension-point, чтобы держать структуру List/Form/Detail симметричной плану F.3b
 * и иметь явное место для будущего expandable-row detail (env-vars / repo mapping /
 * last_run summary) без повторного редактирования ScheduleListSection.
 *
 * R9-совместимо: НЕ добавляет и НЕ удаляет DOM v1 (в композиторе не монтируется по умолчанию).
 */

import { Card, Descriptions, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import {
  gateModeLabels,
  overlapLabels,
  formatTimestamp,
  statusColor,
} from '../hooks';
import type { ScheduleRecord } from '../model';

interface ScheduleDetailSectionProps {
  schedule: ScheduleRecord;
}

export function ScheduleDetailSection({ schedule }: ScheduleDetailSectionProps): JSX.Element {
  const { t } = useTranslation();
  const overlapLabelMap = overlapLabels(t);
  const gateModeLabelMap = gateModeLabels(t);
  return (
    <Card size="small" className="schedule-detail-card">
      <Descriptions size="small" column={1} bordered>
        <Descriptions.Item label={t('schedule.colStatus')}>
          <Tag color={statusColor(schedule.status)}>
            {schedule.status || t('common.unknown')}
          </Tag>
        </Descriptions.Item>
        <Descriptions.Item label={t('runLaunch.fieldGateMode')}>
          {gateModeLabelMap[schedule.gate_mode || ''] || schedule.gate_mode || '—'}
        </Descriptions.Item>
        <Descriptions.Item label={t('schedule.colOverlap')}>
          {overlapLabelMap[schedule.overlap_strategy || ''] || schedule.overlap_strategy || '—'}
        </Descriptions.Item>
        <Descriptions.Item label={t('schedule.colNextFire')}>
          {formatTimestamp(schedule.next_fire_at)}
        </Descriptions.Item>
        <Descriptions.Item label={t('schedule.fieldTimezone')}>
          {schedule.timezone || '—'}
        </Descriptions.Item>
        <Descriptions.Item label={t('schedule.fieldRepositories')}>
          {(schedule.repository_aliases || []).join(', ') || '—'}
        </Descriptions.Item>
      </Descriptions>
    </Card>
  );
}
