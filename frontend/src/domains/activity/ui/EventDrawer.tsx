/**
 * EventDrawer — карточка события: что произошло, кто, когда, с какого адреса; для изменений
 * настроек и учётных записей — что именно поменялось (old → new).
 * как был аутентифицирован запрос, инстанс-источник — где записано событие. Из карточки
 * открывается история её сущности и проекта — журналом, отфильтрованным по ним.
 *
 * Журнал без контекста (читатель — не аудитор): карточка показывает только факт записи — когда, какое
 * событие и с каким результатом. «Кто» и «Откуда» — «Скрыто», а ссылок на историю нет: они ведут выборкой
 * по сущности и проекту, которая такому читателю закрыта.
 */
import { Alert, Button, Descriptions, Drawer, type DescriptionsProps } from 'antd';
import { useTranslation } from 'react-i18next';
import { RouterButton, TESTIDS } from '@shared/index';
import {
  activityAuthMethodLabel,
  activityCategoryLabel,
  activityEntityLabel,
  activityHistoryPath,
  activityNotes,
  extractFieldChanges,
  activityResultLabel,
  activityResultTone,
  activityTypeLabel,
  activityTypeTone,
  activityEventCaption,
  formatActivityTime,
  type ActivityLabel,
  type UserActivityEvent,
} from '../model';
import { useActivityEventCard } from '../hooks';
import { ActivityChip } from './ActivityChip';

interface EventDrawerProps {
  event: UserActivityEvent | null;
  onClose: () => void;
  /** журнал без контекста: читателю доступны только факты записи — кто, над чем и откуда, скрыто */
  masked: boolean;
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

function detailText(details: Record<string, unknown>, key: string): string {
  const value = details[key];
  return value == null ? '' : String(value);
}

/** Ссылки на выборку журнала: по сущности события и по его проекту — когда они у события есть. */
function historyLinks(event: UserActivityEvent | null, t: ActivityLabel): Array<{ scope: 'entity' | 'project'; to: string; text: string }> {
  if (!event) return [];
  const links: Array<{ scope: 'entity' | 'project'; to: string; text: string }> = [];
  if (event.entity_id) {
    links.push({
      scope: 'entity',
      to: activityHistoryPath({ entity_type: event.entity_type, entity_id: event.entity_id }),
      text: t('activity.historyEntity'),
    });
  }
  if (event.project_id) {
    links.push({ scope: 'project', to: activityHistoryPath({ project_id: event.project_id }), text: t('activity.historyProject') });
  }
  return links;
}

export function EventDrawer({ event: row, onClose, masked }: EventDrawerProps): JSX.Element {
  const { t } = useTranslation();
  const label: ActivityLabel = t;
  // строка без номера (журнал без контекста) читается как есть — запроса нет; остальное — карточка с сервера
  const seq = !masked && row?.seq != null ? row.seq : null;
  const { state, retry } = useActivityEventCard(seq);
  // пока карточка читается (или не прочиталась), показывается строка списка
  const event = state.status === 'ready' ? state.card : row;
  const details = event?.details ?? {};
  const changes = extractFieldChanges(details);
  // строки с названием — причина и число прерванных входов
  const notes = activityNotes(event, label);
  // что карточка показывает строками, из сырого контекста уходит
  const rowKeys = new Set(['attempted_username']);
  notes.forEach((note) => rowKeys.add(note.detail));
  // какой роли не хватило — известно только у отказа в доступе
  const requiredRole = event?.event_type === 'ACCESS_DENIED' ? detailText(details, 'required_role') : '';
  if (requiredRole) rowKeys.add('required_role');
  const context = Object.fromEntries(Object.entries(details).filter(([key, value]) => key !== 'changes'
    && !changes.some((change) => change.field === key)
    && !rowKeys.has(key)
    // код ошибки в details повторяет одноимённое поле события, которое уже показано
    && !(key === 'error_code' && String(value) === event?.error_code)));
  const muted = (value: string): JSX.Element => <span className="activity-drawer-muted">{value}</span>;
  // без контекста ссылок на историю нет: они ведут выборкой по сущности и проекту, которая этому читателю закрыта
  const history = masked ? [] : historyLinks(event, t);

  const items: DescriptionsProps['items'] = [];
  if (event && masked) {
    // только факт записи: кто и откуда — «Скрыто» (пустая строка читалась бы как системное событие),
    // контекста и данных в строке для этого читателя нет
    items.push({ key: 'user', label: t('activity.dUser'), children: t('activity.maskedValue') });
    items.push({ key: 'time', label: t('activity.dTime'), children: formatActivityTime(event.occurred_at) });
    items.push({ key: 'ip', label: t('activity.dIp'), children: t('activity.maskedValue') });
  } else if (event) {
    items.push({
      key: 'user',
      label: t('activity.dUser'),
      children: <>{event.username_snapshot || event.user_id}<br />{muted(event.user_id ?? '')}</>,
    });
    // способ входа «сессия» без сессии — у неудачного входа: входа не было, и строки «Способ входа» тоже нет
    const sessionMethodWithoutSession = event.auth_method === 'session' && !event.session_id;
    if (event.auth_method && !sessionMethodWithoutSession) {
      items.push({ key: 'authMethod', label: t('activity.dAuthMethod'), children: activityAuthMethodLabel(event.auth_method, label) });
    }
    if (event.session_id) {
      items.push({ key: 'session', label: t('activity.dSession'), children: <span className="mono">{event.session_id}</span> });
    }
    if (event.on_behalf_of) {
      items.push({ key: 'onBehalf', label: t('activity.dOnBehalf'), children: <span className="mono">{event.on_behalf_of}</span> });
    }
    // строка «Сущность» — только когда в ней есть что показать: у отказа, выгрузки и чтения журнала объекта нет
    const title = entityTitle(event, label);
    const note = entityNote(event, label);
    if (title || note) {
      items.push({
        key: 'entity',
        label: t('activity.dEntity'),
        children: (
          <>
            {title}
            {note && <><br />{muted(note)}</>}
          </>
        ),
      });
    }
    if (event.project_id) {
      items.push({ key: 'project', label: t('activity.dProject'), children: <span className="mono">{event.project_id}</span> });
    }
    // время журнала — UTC с секундами и отметкой пояса
    items.push({ key: 'time', label: t('activity.dTime'), children: formatActivityTime(event.occurred_at) });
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
    // код ошибки показывается как пришёл: интерфейс не переводит ни имена классов старых строк, ни коды причины новых
    if (event.error_code) {
      items.push({ key: 'errorCode', label: t('activity.dErrorCode'), children: <span className="mono">{event.error_code}</span> });
    }
    if (requiredRole) {
      items.push({ key: 'requiredRole', label: t('activity.dRequiredRole'), children: <span className="mono">{requiredRole}</span> });
    }
    // причина и число прерванных входов — строками, а не сырым JSON
    notes.forEach((note) => {
      items.push({ key: note.key, label: t(note.label), children: note.value });
    });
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
      {/* строки больше нет (очистка по сроку): карточка говорит об этом, а не показывает устаревшую строку */}
      {event && state.status === 'missing' && (
        <Alert
          type="warning"
          showIcon
          className="activity-drawer-alert"
          data-testid={TESTIDS.userActivity.drawerMissing}
          message={t('activity.cardMissing')}
        />
      )}
      {/* сбой чтения — с повтором; строка списка остаётся под объяснением */}
      {event && state.status === 'failed' && (
        <Alert
          type="error"
          showIcon
          className="activity-drawer-alert"
          data-testid={TESTIDS.userActivity.drawerFailed}
          message={t('activity.cardError')}
          action={<Button size="small" onClick={retry} data-testid={TESTIDS.userActivity.drawerRetry}>{t('common.retry')}</Button>}
        />
      )}
      {event && state.status !== 'missing' && (
        <div className="activity-drawer" data-testid={TESTIDS.userActivity.drawer}>
          {state.status === 'loading' && (
            <div className="activity-drawer-muted" data-testid={TESTIDS.userActivity.drawerLoading}>{t('activity.cardLoading')}</div>
          )}
          <div className="activity-drawer-chips">
            <ActivityChip tone={activityTypeTone(event.event_type)}>{activityTypeLabel(event.event_type, label)}</ActivityChip>
            <ActivityChip tone={activityResultTone(event.result)}>{activityResultLabel(event.result, label)}</ActivityChip>
          </div>
          {/* карточка начинается предложением о событии, а технический код действия стоит под ним;
              без контекста предложение — название типа: во фразе о событии остались бы пустые имена */}
          <div>
            <div className="activity-drawer-title">
              {activityEventCaption(event, masked, label)}
            </div>
            <div className="activity-drawer-action mono">{event.action}</div>
          </div>

          {/* без контекста карточка говорит об этом сама: что здесь видно и кто видит остальное */}
          {masked && (
            <Alert
              type="info"
              showIcon
              className="activity-drawer-alert"
              data-testid={TESTIDS.userActivity.drawerAlertMasked}
              message={t('activity.maskedBanner')}
            />
          )}

          <Descriptions bordered size="small" column={1} className="activity-drawer-desc" items={items} />

          {history.length > 0 && (
            <div className="activity-drawer-section">
              <div className="activity-drawer-section-title">{t('activity.dHistory')}</div>
              <div className="activity-drawer-links">
                {history.map((link) => (
                  // настоящая ссылка: открывается и в новой вкладке; в этой — закрывает карточку над новой выборкой
                  <RouterButton
                    key={link.scope}
                    type="link"
                    size="small"
                    to={link.to}
                    onClick={onClose}
                    data-testid={TESTIDS.userActivity.history(link.scope)}
                  >
                    {link.text}
                  </RouterButton>
                ))}
              </div>
            </div>
          )}

          {/* изменения и контекст — данные события: тому, кто видит только факт записи, они не показываются,
              даже если строка пришла с ними */}
          {!masked && changes.length > 0 && (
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

          {!masked && Object.keys(context).length > 0 && (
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
