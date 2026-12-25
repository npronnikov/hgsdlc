/**
 * UserActivityPage — журнал действий пользователей для администратора и аудитора:
 * все фильтры и обновление в шапке, сводка за сутки, таблица со строкой быстрых
 * фильтров и действий над списком, карточка события.
 * Фильтры выборки хранит адрес страницы — ссылку можно передать. Страница не ходит
 * в сеть — только через useUserActivity.
 *
 * Администратору без роли аудитора сервер отдаёт только факт записи событий: такой читатель узнаётся
 * по роли ещё до первого запроса, а правду о режиме говорит сервер. Поиск ему не показывается
 * (свободный поиск закрыт), а над таблицей стоит объяснение.
 */
import { useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import {
  Alert,
  Button,
  Card,
  DatePicker,
  Empty,
  Input,
  Select,
  Space,
  Switch,
  Tag,
  Tooltip,
} from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { CloseOutlined, DownloadOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons';
import { HeaderActionsPortal } from '@app/shell';
import { TESTIDS, isAdmin, useAuth } from '@shared/index';
import { useActivityActors, useUserActivity } from '../hooks';
import {
  ACTIVITY_EVENT_TYPES,
  activityCategoryLabel,
  activityCategoryLock,
  activityEntityLabel,
  activityTypeLabel,
  dayRangeFilters,
  hasActiveFilters,
  humanize,
  isTypeDisabled,
  isTypeUnavailable,
  shortId,
  utcCalendarDate,
  type ActivityCategoryKey,
  type ActivityCategorySettings,
  type ActivityEventType,
  type ActivityFilters,
  type ActivityLabel,
  type ActivityResult,
  type UserActivityActor,
  type UserActivityEvent,
} from '../model';
import { ActivityPresets } from './ActivityPresets';
import { EventDrawer } from './EventDrawer';
import { UserActivityTable } from './UserActivityTable';

const { RangePicker } = DatePicker;
const RESULTS: readonly ActivityResult[] = ['SUCCESS', 'FAILURE', 'DENIED'];
const SETTINGS_PATH = '/settings?section=user-activity';

type SummaryTone = 'failed' | 'pending' | 'progress';

function SummaryCard({ label, value, tone, hint }: { label: string; value: number | string; tone?: SummaryTone; hint?: string }): JSX.Element {
  const valueTone = tone === 'failed' ? 'activity-value-err' : tone === 'pending' ? 'activity-value-warn' : '';
  // подсказка на названии: что именно посчитано, не помещается в саму карточку;
  // название получает фокус, чтобы подсказка открывалась и с клавиатуры, а не только по наведению
  const caption = <div className="card-label" tabIndex={hint ? 0 : undefined}>{label}</div>;
  return (
    <Card className={`requests-summary-card${tone ? ` requests-summary-card-${tone}` : ''}`} hoverable size="small">
      {hint ? <Tooltip title={hint} trigger={['hover', 'focus']}>{caption}</Tooltip> : caption}
      <div className={`requests-summary-value${valueTone ? ` ${valueTone}` : ''}`}>{value}</div>
    </Card>
  );
}

/** Фильтр выборки, у которого нет своего поля в шапке: приходит ссылкой — из карточки события или из переданного адреса. */
interface ScopeFilter {
  field: 'user' | 'entity' | 'project';
  text: string;
  /** полный идентификатор — в подсказке: в самом чипе он укорочен */
  full?: string;
}

function scopeFilters(filters: ActivityFilters, t: ActivityLabel): ScopeFilter[] {
  const scope: ScopeFilter[] = [];
  if (filters.user) scope.push({ field: 'user', text: t('activity.scopeUser', { value: filters.user }) });
  if (filters.entity_type || filters.entity_id) {
    scope.push({
      field: 'entity',
      text: t('activity.scopeEntity', {
        type: activityEntityLabel(filters.entity_type, t) || humanize(filters.entity_type ?? ''),
        id: shortId(filters.entity_id),
      }),
      full: filters.entity_id,
    });
  }
  if (filters.project_id) scope.push({ field: 'project', text: t('activity.scopeProject', { id: shortId(filters.project_id) }) });
  return scope;
}

/**
 * «Показывать просмотры» — переключатель записи просмотров: тот же маршрут и то же
 * право, что в разделе настроек журнала. Обязательный тип политика выключить не даёт.
 */
function ViewsSwitch({ category, saving, onChange }: {
  category: ActivityCategorySettings | undefined;
  saving: boolean;
  onChange: (enabled: boolean) => void;
}): JSX.Element {
  const { t } = useTranslation();
  const lock = activityCategoryLock(category);
  // подсказка открывается и на фокусе переключателя: что он делает или почему заблокирован
  const hint = category?.mandatory && category.enabled ? t('activity.showViewsMandatory') : t('activity.showViewsHint');
  return (
    <Space size={6} className="activity-views">
      <Tooltip title={hint} trigger={['hover', 'focus']}>
        <Switch
          size="small"
          aria-label={t('activity.showViews')}
          checked={Boolean(category?.enabled)}
          // пока состояние типа неизвестно, переключатель не обещает ничего
          disabled={!category || saving || lock.enabled}
          loading={saving}
          onChange={(checked) => onChange(checked)}
          data-testid={TESTIDS.userActivity.viewsSwitch}
        />
      </Tooltip>
      <span className="activity-table-toolbar-label">{t('activity.showViews')}</span>
    </Space>
  );
}

/** Тип, который не записывается, остаётся в фильтре с пометкой — чтобы «пусто» не было загадкой. */
function typeOptions(types: readonly ActivityEventType[], off: (type: ActivityEventType) => boolean, label: ActivityLabel) {
  return types.map((type) => {
    const title = activityTypeLabel(type, label);
    return {
      value: type,
      // знак «✕» экранный диктор читал бы буквально — у него есть слова для него
      label: off(type) ? (
        <>
          {title} · <span role="img" aria-label={label('activity.typeOffMark')}>✕</span>
        </>
      ) : title,
    };
  });
}

export function UserActivityPage(): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { user } = useAuth();
  const label: ActivityLabel = t;
  const {
    events, summary, loading, exporting, error, summaryFailed, masked,
    page, pageSize, total, onPageChange,
    filters, setFilters, applyPreset, resetFilters, reload, exportCsv,
    savingViews, setViewsEnabled,
  } = useUserActivity();
  // подсказки фильтра по пользователю — только тому, кто видит контекст журнала
  const { actors, actorsLoading, setActorQuery, loadRecentActors } = useActivityActors(!masked);
  const [selected, setSelected] = useState<UserActivityEvent | null>(null);
  // выбранный субъект остаётся подсказкой со своим именем, когда поиск очистил список
  const [pickedActor, setPickedActor] = useState<UserActivityActor | null>(null);
  const userOptions = useMemo(() => {
    const kept = pickedActor && pickedActor.user_id === filters.user && !actors.some((actor) => actor.user_id === pickedActor.user_id)
      ? [pickedActor]
      : [];
    return [...kept, ...actors].map((actor) => ({
      value: actor.user_id,
      label: actor.username_snapshot ? `${actor.username_snapshot} (${actor.user_id})` : actor.user_id,
    }));
  }, [actors, pickedActor, filters.user]);

  // настройки журнала сервер отдаёт только администратору
  const canConfigure = isAdmin(user);
  // таблица журнала может не читаться: тогда сводка приходит с counts_available: false и без счётчиков,
  // а то, что всё же придёт с таким флагом, числом не показывается
  const countsKnown = summary?.counts_available !== false;
  const number = (value: unknown): number | undefined => (typeof value === 'number' && Number.isFinite(value) ? value : undefined);
  const count = (value: unknown): number | undefined => (countsKnown ? number(value) : undefined);
  const disabledList = countsKnown && Array.isArray(summary?.disabled_categories) ? summary?.disabled_categories : undefined;
  const disabled: ActivityCategoryKey[] = disabledList ?? [];
  const disabledKnown = disabledList !== undefined;
  const categories = summary?.categories;
  // счётчики писателя живут в памяти узла и верны и тогда, когда таблица не читается
  const failedWrites = number(summary?.failed_writes);
  const lost = number(summary?.lost_writes);
  // не дошедшие до очереди писателя: в failed_writes их нет — записывать было нечего
  const dropped = number(summary?.dropped_writes);
  const pending = number(summary?.pending_writes);
  // не принятые с первого раза события дописываются повтором — это не потеря; ждут хранилища сейчас — отдельно
  // потерянные в этом числе не «дозаписаны»: у них своя карточка. Ответ без lost_writes — от сервера, который их не считал
  const retried = failedWrites === undefined ? undefined : Math.max(0, failedWrites - (lost ?? 0));
  // ждут хранилища, потеряны или не дошли до него: запись отстаёт, и счётчики писателя приходят даже тогда, когда таблица не читается
  const lagging = (pending ?? 0) > 0 || (lost ?? 0) > 0 || (dropped ?? 0) > 0;
  const filtersActive = hasActiveFilters(filters);
  const selectedTypes = filters.types ?? [];
  // все выбранные типы выключены в настройках или ещё не записываются → объясняем это, а не показываем «нет данных»
  const selectedAllUnavailable = selectedTypes.length > 0 && selectedTypes.every((type) => isTypeUnavailable(type, categories));
  const selectedAllDisabled = !selectedAllUnavailable
    && selectedTypes.length > 0 && selectedTypes.every((type) => isTypeDisabled(type, disabled));
  const typeIsOff = (type: ActivityEventType): boolean => isTypeDisabled(type, disabled) || isTypeUnavailable(type, categories);
  const viewsOff = isTypeDisabled('USER_VIEW', disabled);
  const viewCategory = categories?.find((item) => item.key === 'user_view');
  const scope = scopeFilters(filters, t);

  const period = useMemo<[Dayjs | null, Dayjs | null] | null>(() => {
    // колонка времени — в UTC: выбор периода показывает и выбирает те же календарные дни
    const day = (iso?: string): Dayjs | null => (iso ? dayjs(utcCalendarDate(iso)) : null);
    const from = day(filters.from);
    const to = day(filters.to);
    return from || to ? [from, to] : null;
  }, [filters.from, filters.to]);

  const openSettings = (): void => navigate(SETTINGS_PATH);
  const clearPreset = <T extends Record<string, unknown>>(patch: T): T => ({ ...patch, preset: undefined });
  const clearScope = (field: ScopeFilter['field']): void => setFilters((prev) => clearPreset({
    ...prev,
    ...(field === 'user'
      ? { user: undefined }
      : field === 'project' ? { project_id: undefined } : { entity_type: undefined, entity_id: undefined }),
  }));

  const emptyText = selectedAllUnavailable ? (
    <Empty
      image={Empty.PRESENTED_IMAGE_SIMPLE}
      data-testid={TESTIDS.userActivity.empty}
      description={(
        <div className="activity-empty-title">
          {t('activity.typeUnavailableTitle', { type: selectedTypes.map((type) => activityTypeLabel(type, label)).join(', ') })}
        </div>
      )}
    />
  ) : selectedAllDisabled ? (
    <Empty
      image={Empty.PRESENTED_IMAGE_SIMPLE}
      data-testid={TESTIDS.userActivity.empty}
      description={(
        <>
          <div className="activity-empty-title">
            {t('activity.typeDisabledTitle', { type: selectedTypes.map((type) => activityTypeLabel(type, label)).join(', ') })}
          </div>
          <div className="activity-empty-hint">
            {canConfigure ? t('activity.typeDisabledHint') : t('activity.askAdministrator')}
          </div>
          {canConfigure && <Button type="primary" onClick={openSettings}>{t('activity.openSettings')}</Button>}
        </>
      )}
    />
  ) : (
    <Empty
      image={Empty.PRESENTED_IMAGE_SIMPLE}
      data-testid={TESTIDS.userActivity.empty}
      description={(
        <>
          <div className="activity-empty-title">{t('activity.empty')}</div>
          {filtersActive && (
            <>
              <div className="activity-empty-hint">{t('activity.emptyHint')}</div>
              <Button onClick={resetFilters} data-testid={TESTIDS.userActivity.resetFilters}>{t('activity.resetFilters')}</Button>
            </>
          )}
        </>
      )}
    />
  );

  return (
    <div className="cards-page activity-page requests-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls requests-header activity-header">
          <Space wrap className="activity-controls">
            {/* свободный поиск сервер закрыл тому, кто видит только факт записи: поля нет */}
            {!masked && (
              <>
              <Input
                allowClear
                value={filters.q ?? ''}
                onChange={(event) => setFilters((prev) => clearPreset({ ...prev, q: event.target.value }))}
                placeholder={t('activity.searchPlaceholder')}
                // одно заполнителем поле не названо: у экранного диктора заполнитель не всегда читается
                aria-label={t('activity.searchLabel')}
                // подсказка о поиске по идентификатору — в title: всплывает при наведении и не закрывает поле при вводе
                title={t('activity.searchHint')}
                prefix={<SearchOutlined />}
                style={{ width: 236 }}
                data-testid={TESTIDS.userActivity.search}
              />
              {/* значением фильтра — идентификатор субъекта: сервер выбирает по нему, имя из подсказки — только подпись */}
              <Select
                showSearch
                allowClear
                filterOption={false}
                style={{ width: 208 }}
                value={filters.user ?? undefined}
                onChange={(value: string | undefined) => {
                  setPickedActor(actors.find((actor) => actor.user_id === value) ?? null);
                  setFilters((prev) => clearPreset({ ...prev, user: value || undefined }));
                }}
                onSearch={setActorQuery}
                // фильтр в фокусе с пустым вводом: список недавних субъектов журнала
                onFocus={loadRecentActors}
                options={userOptions}
                loading={actorsLoading}
                placeholder={t('activity.userPlaceholder')}
                aria-label={t('activity.userFilterLabel')}
                data-testid={TESTIDS.userActivity.userSelect}
              />
              </>
            )}
            <Select
              allowClear
              mode="multiple"
              maxTagCount="responsive"
              style={{ width: 140 }}
              value={filters.types}
              onChange={(value: ActivityEventType[]) => setFilters((prev) => clearPreset({ ...prev, types: value.length ? value : undefined }))}
              options={typeOptions(ACTIVITY_EVENT_TYPES, typeIsOff, label)}
              placeholder={t('activity.typesPlaceholder')}
              data-testid={TESTIDS.userActivity.typeSelect}
            />
            <Select
              allowClear
              style={{ width: 104 }}
              value={filters.result ?? undefined }
              onChange={(value: ActivityResult | undefined) => setFilters((prev) => clearPreset({ ...prev, result: value ?? null }))}
              options={RESULTS.map((result) => ({ value: result, label: t(`activity.result.${result}`) }))}
              placeholder={t('activity.resultPlaceholder')}
              data-testid={TESTIDS.userActivity.resultSelect}
            />
            <RangePicker
              value={period}
              placeholder={[t('activity.periodFrom'), t('activity.periodTo')]}
              style={{ width: 208 }}
              onChange={(values) => setFilters((prev) => clearPreset({
                ...prev,
                ...dayRangeFilters(values?.[0]?.toDate() ?? null, values?.[1]?.toDate() ?? null),
              }))}
            />
            <Button icon={<ReloadOutlined />} onClick={reload} loading={loading}>{t('common.refresh')}</Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      {error && (
        <Alert
          type="error"
          showIcon
          message={error}
          action={<Button size="small" onClick={reload}>{t('common.retry')}</Button>}
        />
      )}
      {/* сводка не перечиталась (хранилище занято ждущими событиями): карточки держат прежние значения, а не «—» */}
      {summaryFailed && (
        <Alert
          type="error"
          showIcon
          data-testid={TESTIDS.userActivity.alertSummary}
          message={t('activity.errorSummary')}
          description={summary ? t('activity.errorSummaryStale') : undefined}
          action={<Button size="small" onClick={reload}>{t('common.retry')}</Button>}
        />
      )}

      {/* выключенный тип не молчит: страница говорит, почему событий нет */}
      {disabled.length > 0 && (
        <Alert
          type="warning"
          showIcon
          data-testid={TESTIDS.userActivity.alertDisabled}
          message={t('activity.disabledBanner', {
            count: disabled.length,
            types: disabled.map((category) => activityCategoryLabel(category, label)).join(', '),
          })}
          // тому, кто не меняет настройки журнала, сказано, кто включит запись просмотров
          description={!canConfigure && viewsOff ? t('activity.viewsOffHint') : undefined}
          action={canConfigure ? <Button size="small" onClick={openSettings}>{t('activity.openSettings')}</Button> : undefined}
        />
      )}
      {/* запись отстаёт: события ждут хранилища, потеряны им или не дошли до него. Говорим об этом по счётчикам
          писателя — они приходят и тогда, когда таблица журнала не читается и счётчики сводки неизвестны */}
      {lagging && ((pending ?? 0) > 0 ? (
        <Alert
          type="warning"
          showIcon
          data-testid={TESTIDS.userActivity.alertPending}
          message={t('activity.pendingBanner', { count: pending })}
          description={t('activity.pendingBannerHint')}
        />
      ) : (
        <Alert
          type="error"
          showIcon
          data-testid={TESTIDS.userActivity.alertPending}
          // каждого вида потери — своя строка: они считаются порознь и по-разному объясняются
          message={(
            <>
              {(lost ?? 0) > 0 && <div>{t('activity.lostBanner', { count: lost })}</div>}
              {(dropped ?? 0) > 0 && <div>{t('activity.droppedBanner', { count: dropped })}</div>}
            </>
          )}
          description={(
            <>
              {(lost ?? 0) > 0 && <div>{t('activity.lostBannerHint')}</div>}
              {(dropped ?? 0) > 0 && <div>{t('activity.droppedBannerHint')}</div>}
            </>
          )}
        />
      ))}

      <div className="requests-summary-grid activity-summary">
        <SummaryCard label={t('activity.statTotal')} value={count(summary?.total_24h) ?? '—'} />
        <SummaryCard label={t('activity.statFailedLogins')} value={count(summary?.failed_logins_24h) ?? '—'} tone="failed" />
        <SummaryCard
          label={t('activity.statRetried')}
          value={retried ?? '—'}
          tone={(retried ?? 0) > 0 ? 'pending' : undefined}
          hint={t('activity.statRetriedHint')}
        />
        <SummaryCard
          label={t('activity.statLost')}
          value={lost ?? '—'}
          tone={(lost ?? 0) > 0 ? 'failed' : undefined}
          hint={t('activity.statLostHint')}
        />
        <SummaryCard
          label={t('activity.statDropped')}
          value={dropped ?? '—'}
          tone={(dropped ?? 0) > 0 ? 'failed' : undefined}
          hint={t('activity.statDroppedHint')}
        />
        {/* пока сводка не прочитана, «0» было бы утверждением, что ничего не выключено */}
        <SummaryCard
          label={t('activity.statDisabled')}
          value={disabledKnown ? disabled.length : '—'}
          tone={disabledKnown && disabled.length > 0 ? 'pending' : undefined}
        />
      </div>

      {/* журнал без контекста: сервер отдаёт этому читателю только факт записи — страница говорит об этом
          у самой таблицы, которая это показывает */}
      {masked && (
        <Alert
          type="info"
          showIcon
          data-testid={TESTIDS.userActivity.alertMasked}
          message={t('activity.maskedBanner')}
        />
      )}

      <Card className="requests-table-card activity-table-card" data-testid={TESTIDS.userActivity.tableCard}>
        {/* Шапка однострочная: действия над списком живут у самого списка, а не в ней */}
        <div className="activity-table-toolbar">
          <ActivityPresets value={filters.preset} onChange={applyPreset} />
          <div className="activity-table-toolbar-actions">
            {scope.length > 0 && (
              <div className="activity-table-scope" data-testid={TESTIDS.userActivity.scopeFilters}>
                <span className="activity-table-toolbar-label">{t('activity.scopeFilters')}</span>
                {scope.map((item) => (
                  // полный идентификатор — в подсказке чипа; чип получает фокус, чтобы подсказка открывалась и с клавиатуры
                  <Tooltip key={item.field} title={item.full} trigger={['hover', 'focus']}>
                    <Tag
                      closable
                      tabIndex={item.full ? 0 : undefined}
                      onClose={(event) => {
                        // чип следует за фильтром: снимается фильтр, а не скрывается сам чип
                        event.preventDefault();
                        clearScope(item.field);
                      }}
                      closeIcon={<CloseOutlined data-testid={TESTIDS.userActivity.scopeFilterClose(item.field)} />}
                      data-testid={TESTIDS.userActivity.scopeFilter(item.field)}
                    >
                      {item.text}
                    </Tag>
                  </Tooltip>
                ))}
              </div>
            )}
            {canConfigure && (
              <ViewsSwitch category={viewCategory} saving={savingViews} onChange={(checked) => void setViewsEnabled(checked)} />
            )}
            {filtersActive && (
              <Button size="small" onClick={resetFilters} data-testid={TESTIDS.userActivity.toolbarReset}>
                {t('activity.resetFilters')}
              </Button>
            )}
            {/* предел выгрузки назван в подсказке: обрезанный файл не должен стать неожиданностью */}
            <Tooltip title={t('activity.exportCsvHint')} trigger={['hover', 'focus']}>
              <Button
                size="small"
                icon={<DownloadOutlined />}
                onClick={() => void exportCsv()}
                loading={exporting}
                data-testid={TESTIDS.userActivity.exportCsv}
              >
                {t('activity.exportCsv')}
              </Button>
            </Tooltip>
          </div>
        </div>
        <UserActivityTable
          events={events}
          loading={loading}
          masked={masked}
          page={page}
          pageSize={pageSize}
          total={total}
          onPageChange={onPageChange}
          // после ошибки загрузки «событий нет» со сбросом фильтров спорило бы с баннером ошибки над ним
          emptyText={error ? t('activity.notLoaded') : emptyText}
          onRowClick={setSelected}
        />
      </Card>

      <EventDrawer event={selected} masked={masked} onClose={() => setSelected(null)} />
    </div>
  );
}
