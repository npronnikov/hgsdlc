/**
 * EventDrawer — карточка события: кто, что, когда, с какого адреса; для изменений
 * ролей и настроек — что именно поменялось (old → new). Способ входа и сессия —
 * как был аутентифицирован запрос, инстанс-источник — где записано событие,
 * текст ошибки — чем кончилось неуспешное событие.
 */
import { Alert, Descriptions, Drawer, Tag, type DescriptionsProps } from 'antd';
import { CalendarOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { formatDate, TESTIDS } from '@shared/index';
import {
  activityAuthMethodLabel,
  activityCategoryLabel,
  activityEntityLabel,
  extractFieldChanges,
  activityResultLabel,
  activityResultTone,
  activityTypeLabel,
  activityTypeTone,
  type ActivityLabel,
  type UserActivityEvent,
} from '../model';
import { ActivityChip } from './ActivityChip';

interface EventDrawerProps {
  event: UserActivityEvent | null;
  onClose: () => void;
}

/** Название сущности; тип журнала показываем его названием, а не ключом. */
function entityTitle(event: UserActivityEvent, label: ActivityLabel): string {
  if (event.entity_type === 'activity_category') {
    return activityCategoryLabel(event.entity_id ?? '', label);
  }
  return event.entity_title ?? '';
}

/** Строка под названием сущности: тип и идентификатор. */
function entityNote(event: UserActivityEvent, label: ActivityLabel): string {
  if (event.entity_type === 'activity_category' || !event.entity_id) {
    return '';
  }
  const type = activityEntityLabel(event.entity_type, label);
  return type ? `${type} · ${event.entity_id}` : event.entity_id;
}

export function EventDrawer({ event, onClose }: EventDrawerProps): JSX.Element {
  const { t } = useTranslation();
  const label: ActivityLabel = t;
  const changes = extractFieldChanges(event?.details);
  const shownKeys = new Set(['changes', ...changes.map((change) => change.field), 'attempted_username']);
  const context = Object.fromEntries(Object.entries(event?.details ?? {}).filter(([key]) => !shownKeys.has(key)));
  const muted = (value: string): JSX.Element => <span className="activity-drawer-muted">{value}</span>;

  const items: DescriptionsProps['items'] = [];
  if (event) {
    items.push({
      key: 'user',
      label: t('activity.dUser'),
      children: <>{event.username_snapshot || event.user_id}<br />{muted(event.user_id)}</>,
    });
    // как вошёл и в рамках какой сессии — есть только у событий, пришедших из запроса
    if (event.auth_method) {
      items.push({ key: 'authMethod', label: t('activity.dAuthMethod'), children: activityAuthMethodLabel(event.auth_method, label) });
    }
    if (event.session_id) {
      items.push({ key: 'session', label: t('activity.dSession'), children: <span className="mono">{event.session_id}</span> });
    }
    if (event.on_behalf_of) {
      items.push({ key: 'onBehalf', label: t('activity.dOnBehalf'), children: <span className="mono">{event.on_behalf_of}</span> });
    }
    if (event.entity_type || event.entity_id || event.entity_title) {
      items.push({
        key: 'entity',
        label: t('activity.dEntity'),
        children: (
          <>
            {entityTitle(event, label)}
            {entityNote(event, label) && <><br />{muted(entityNote(event, label))}</>}
          </>
        ),
      });
    }
    if (event.project_id) {
      items.push({ key: 'project', label: t('activity.dProject'), children: <span className="mono">{event.project_id}</span> });
    }
    items.push({ key: 'time', label: t('activity.dTime'), children: formatDate(event.occurred_at) });
    items.push({
      key: 'ip',
      label: t('activity.dIp'),
      children: event.ip
        ? <><span className="mono">{event.ip}</span>{event.user_agent && <br />}{event.user_agent && muted(event.user_agent)}</>
        : muted(t('activity.dNoRequest')),
    });
    if (event.http_method) {
      items.push({
        key: 'request',
        label: t('activity.dRequest'),
        children: <span className="mono">{event.http_method} {event.http_path}{event.status_code ? ` · ${event.status_code}` : ''}</span>,
      });
    }
    if (event.error_code) {
      items.push({ key: 'errorCode', label: t('activity.dErrorCode'), children: <span className="mono">{event.error_code}</span> });
    }
    // полный текст ошибки — только у неуспешного события, рядом с кодом
    if (event.error_message) {
      items.push({ key: 'errorMessage', label: t('activity.dErrorMessage'), children: event.error_message });
    }
    // каким инстансом записано событие: у платформы их может быть несколько
    if (event.source_node) {
      items.push({ key: 'sourceNode', label: t('activity.dSourceNode'), children: <span className="mono">{event.source_node}</span> });
    }
    // по идентификатору запроса события одного обращения к платформе собираются вместе
    if (event.request_id) {
      items.push({ key: 'requestId', label: t('activity.dRequestId'), children: <span className="mono">{event.request_id}</span> });
    }
  }

  return (
    <Drawer
      title={t('activity.drawerTitle')}
      width={580}
      open={Boolean(event)}
      onClose={onClose}
      destroyOnHidden
    >
      {event && (
        <div className="activity-drawer" data-testid={TESTIDS.userActivity.drawer}>
          <div className="activity-drawer-chips">
            <ActivityChip tone={activityTypeTone(event.event_type)}>{activityTypeLabel(event.event_type, label)}</ActivityChip>
            <ActivityChip tone={activityResultTone(event.result)}>{activityResultLabel(event.result, label)}</ActivityChip>
            {event.is_scheduled && <Tag className="status-chip status-chip-info"><CalendarOutlined /> {t('activity.scheduledBadge')}</Tag>}
          </div>
          <div className="activity-drawer-action mono">{event.action}</div>

          {event.is_scheduled && (
            <Alert type="info" showIcon className="activity-drawer-alert" message={t('activity.scheduledHint')} />
          )}

          <Descriptions bordered size="small" column={1} className="activity-drawer-desc" items={items} />

          {changes.length > 0 && (
            <div className="activity-drawer-section">
              <div className="activity-drawer-section-title">{t('activity.dChanges')}</div>
              <div className="activity-diff">
                {changes.map((change) => (
                  <div className="activity-diff-row" key={change.field}>
                    <span className="mono activity-diff-field">{change.field}</span>
                    {change.concealed ? (
                      muted(t('activity.dChangedConcealed'))
                    ) : (
                      <span className="activity-diff-values">
                        <span className="activity-diff-old mono">{change.old ?? '—'}</span>
                        <span className="activity-diff-arrow">→</span>
                        <span className="activity-diff-new mono">{change.next ?? '—'}</span>
                      </span>
                    )}
                  </div>
                ))}
              </div>
            </div>
          )}

          {Object.keys(context).length > 0 && (
            <div className="activity-drawer-section">
              <div className="activity-drawer-section-title">{t('activity.dContext')}</div>
              <pre className="code-block activity-drawer-context">{JSON.stringify(context, null, 2)}</pre>
            </div>
          )}
        </div>
      )}
    </Drawer>
  );
}
