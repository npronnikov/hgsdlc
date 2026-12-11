/**
 * UserActivityPage — журнал действий пользователей для администратора и аудитора:
 * все фильтры и обновление в шапке, сводка за сутки, таблица со строкой быстрых
 * фильтров и действий над списком, карточка события.
 * Страница не ходит в сеть — только через useUserActivity.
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
} from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { DownloadOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons';
import { HeaderActionsPortal } from '@app/shell';
import { TESTIDS, canManageUsers, useAuth } from '@shared/index';
import { useUserActivity } from '../hooks';
import {
  ACTIVITY_EVENT_TYPES,
  activityCategoryLabel,
  activityTypeLabel,
  dayRangeFilters,
  hasActiveFilters,
  isTypeDisabled,
  isTypeUnavailable,
  type ActivityEventType,
  type ActivityLabel,
  type ActivityResult,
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
  return (
    <Card className={`requests-summary-card${tone ? ` requests-summary-card-${tone}` : ''}`} hoverable size="small">
      {/* подсказка на названии: что именно посчитано, не помещается в саму карточку */}
      <div className="card-label" title={hint}>{label}</div>
      <div className={`requests-summary-value${valueTone ? ` ${valueTone}` : ''}`}>{value}</div>
    </Card>
  );
}

/** Тип, который не записывается, остаётся в фильтре с пометкой — чтобы «пусто» не было загадкой. */
function typeOptions(types: readonly ActivityEventType[], off: (type: ActivityEventType) => boolean, label: ActivityLabel) {
  return types.map((type) => {
    const title = activityTypeLabel(type, label);
    return { value: type, label: off(type) ? `${title} · ✕` : title };
  });
}

export function UserActivityPage(): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { user } = useAuth();
  const label: ActivityLabel = t;
  const {
    events, summary, loading, loadingMore, exporting, hasMore, error,
    filters, setFilters, applyPreset, resetFilters, reload, loadMore, exportCsv,
  } = useUserActivity();
  const [selected, setSelected] = useState<UserActivityEvent | null>(null);

  const canConfigure = canManageUsers(user);
  const disabled = summary?.disabled_categories ?? [];
  const categories = summary?.categories;
  // не принятые с первого раза события дописываются повтором — это не потеря; ждут хранилища сейчас — отдельно
  // потерянные в этом числе не «дозаписаны»: у них своя карточка
  const lost = summary?.lost_writes ?? 0;
  const retried = Math.max(0, (summary?.failed_writes ?? 0) - lost);
  const pending = summary?.pending_writes ?? 0;
  const filtersActive = hasActiveFilters(filters);
  const selectedTypes = filters.types ?? [];
  // все выбранные типы выключены в настройках или ещё не записываются → объясняем это, а не показываем «нет данных»
  const selectedAllUnavailable = selectedTypes.length > 0 && selectedTypes.every((type) => isTypeUnavailable(type, categories));
  const selectedAllDisabled = !selectedAllUnavailable
    && selectedTypes.length > 0 && selectedTypes.every((type) => isTypeDisabled(type, disabled));
  const typeIsOff = (type: ActivityEventType): boolean => isTypeDisabled(type, disabled) || isTypeUnavailable(type, categories);
  const otherDisabled = disabled.filter((category) => category !== 'secret_view');

  const period = useMemo<[Dayjs | null, Dayjs | null] | null>(() => {
    const from = filters.from ? dayjs(filters.from) : null;
    const to = filters.to ? dayjs(filters.to) : null;
    return from || to ? [from, to] : null;
  }, [filters.from, filters.to]);

  const openSettings = (): void => navigate(SETTINGS_PATH);
  const clearPreset = <T extends Record<string, unknown>>(patch: T): T => ({ ...patch, preset: undefined });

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
            <Input
              allowClear
              value={filters.q ?? ''}
              onChange={(event) => setFilters((prev) => clearPreset({ ...prev, q: event.target.value }))}
              placeholder={t('activity.searchPlaceholder')}
              prefix={<SearchOutlined />}
              style={{ width: 236 }}
              data-testid={TESTIDS.userActivity.search}
            />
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

      {/* выключенный тип не молчит: страница говорит, почему событий нет */}
      {isTypeDisabled('SECRET_VIEW', disabled) && (
        <Alert
          type="error"
          showIcon
          data-testid={TESTIDS.userActivity.alertSecretOff}
          message={t('activity.secretOffTitle')}
          description={canConfigure ? t('activity.secretOffHint') : t('activity.askAdministrator')}
          action={canConfigure ? <Button size="small" type="primary" onClick={openSettings}>{t('activity.openSettings')}</Button> : undefined}
        />
      )}
      {otherDisabled.length > 0 && (
        <Alert
          type="warning"
          showIcon
          data-testid={TESTIDS.userActivity.alertDisabled}
          message={t('activity.disabledBanner', {
            count: otherDisabled.length,
            types: otherDisabled.map((category) => activityCategoryLabel(category, label)).join(', '),
          })}
          action={canConfigure ? <Button size="small" onClick={openSettings}>{t('activity.openSettings')}</Button> : undefined}
        />
      )}
      {/* запись отстаёт: событие не потеряно, но ещё не в хранилище — говорим об этом, а не молчим */}
      {pending > 0 && (
        <Alert
          type="warning"
          showIcon
          data-testid={TESTIDS.userActivity.alertPending}
          message={t('activity.pendingBanner', { count: pending })}
          description={t('activity.pendingBannerHint')}
        />
      )}

      <div className="requests-summary-grid activity-summary">
        <SummaryCard label={t('activity.statTotal')} value={summary?.total_24h ?? '—'} />
        <SummaryCard label={t('activity.statFailedLogins')} value={summary?.failed_logins_24h ?? '—'} tone="failed" />
        <SummaryCard label={t('activity.statScheduled')} value={summary?.scheduled_24h ?? '—'} tone="progress" />
        <SummaryCard
          label={t('activity.statRetried')}
          value={summary ? retried : '—'}
          tone={retried > 0 ? 'pending' : undefined}
          hint={t('activity.statRetriedHint')}
        />
        <SummaryCard
          label={t('activity.statLost')}
          value={summary?.lost_writes ?? '—'}
          tone={lost > 0 ? 'failed' : undefined}
          hint={t('activity.statLostHint')}
        />
        <SummaryCard label={t('activity.statDisabled')} value={disabled.length} tone={disabled.length > 0 ? 'pending' : undefined} />
      </div>

      <Card className="requests-table-card activity-table-card" data-testid={TESTIDS.userActivity.tableCard}>
        {/* Шапка однострочная: действия над списком живут у самого списка, а не в ней */}
        <div className="activity-table-toolbar">
          <ActivityPresets value={filters.preset} onChange={applyPreset} />
          <div className="activity-table-toolbar-actions">
            {filtersActive && (
              <Button size="small" onClick={resetFilters} data-testid={TESTIDS.userActivity.toolbarReset}>
                {t('activity.resetFilters')}
              </Button>
            )}
            <Button
              size="small"
              icon={<DownloadOutlined />}
              onClick={() => void exportCsv()}
              loading={exporting}
              data-testid={TESTIDS.userActivity.exportCsv}
            >
              {t('activity.exportCsv')}
            </Button>
          </div>
        </div>
        <UserActivityTable
          events={events}
          loading={loading}
          loadingMore={loadingMore}
          hasMore={hasMore}
          emptyText={emptyText}
          onRowClick={setSelected}
          onLoadMore={loadMore}
        />
      </Card>

      <EventDrawer event={selected} onClose={() => setSelected(null)} />
    </div>
  );
}
