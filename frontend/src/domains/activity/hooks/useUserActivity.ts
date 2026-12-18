/**
 * useUserActivity — журнал действий: страница событий (курсорная пагинация), сводка,
 * фильтры, пресеты, выгрузка CSV и включение записи просмотров.
 *
 * Граница ui→api: хук ходит только через api/. Запрос дебаунсится 250 мс и
 * отменяется при смене фильтров; устаревшие ответы отбрасываются по номеру запроса.
 *
 * Фильтры выборки и число открытых страниц живут в адресе страницы: ссылку можно
 * передать, перезагрузка её не теряет, а ссылка из карточки события меняет выборку.
 */
import { useCallback, useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { apiErrorCode, i18n, knownErrorText, message, serverErrorDetail } from '@shared/index';
import { exportUserActivityCsv, fetchUserActivitySummary, listUserActivity, updateUserActivityCategory } from '../api';
import {
  FIRST_PAGE,
  activityPagesFromSearch,
  buildActivitySearch,
  mergeActivityEvents,
  parseActivitySearch,
  presetFilters,
  sameActivityFilters,
  type ActivityFilters,
  type ActivityPreset,
  type UserActivityEvent,
  type UserActivitySummary,
} from '../model';

const DEBOUNCE_MS = 250;
/** Изменения фильтра быстрее этой паузы сливаются в одну запись истории: слово набирают быстрее, чем успевают передумать. */
const HISTORY_MERGE_MS = 700;
/** Пока события ждут хранилища, сводка перечитывается сама: баннер не застревает на устаревшем числе. */
const LAG_POLL_MS = 5000;
const CSV_FILE_NAME = 'user-activity.csv';
/** Текст отказа выгрузки не режется общим пределом тоста: по нему разбирают, что именно отверг сервер. */
const EXPORT_ERROR_TEXT_LIMIT = 300;
/** Тип, чьё включение страница журнала переключает прямо в списке. */
const PAGE_VIEWS_CATEGORY = 'user_view';

/** Фильтры в том виде, в каком они записаны в адрес: так состояние и адрес сравнимы, даже если во вводе остался пробел. */
function asAddress(filters: ActivityFilters): ActivityFilters {
  return parseActivitySearch(buildActivitySearch(filters, FIRST_PAGE));
}

export interface UseUserActivityResult {
  // data
  events: UserActivityEvent[];
  summary: UserActivitySummary | null;
  loading: boolean;
  loadingMore: boolean;
  exporting: boolean;
  hasMore: boolean;
  error: string | null;
  /** сводка не прочиталась; `summary` — последняя полученная, если она была */
  summaryFailed: boolean;
  // filters
  filters: ActivityFilters;
  setFilters: (next: ActivityFilters | ((prev: ActivityFilters) => ActivityFilters)) => void;
  applyPreset: (preset: ActivityPreset | null) => void;
  // actions
  resetFilters: () => void;
  reload: () => void;
  loadMore: () => void;
  exportCsv: () => Promise<boolean>;
  /** переключатель записи просмотров отправляет изменение */
  savingViews: boolean;
  setViewsEnabled: (enabled: boolean) => Promise<void>;
}

export function useUserActivity(): UseUserActivityResult {
  const { t } = useTranslation();
  const [searchParams, setSearchParams] = useSearchParams();
  const [filters, setFiltersState] = useState<ActivityFilters>(() => parseActivitySearch(searchParams));
  // страницы выборки, открытые у отправителя ссылки; единица в адрес не пишется
  const [pages, setPages] = useState(() => activityPagesFromSearch(searchParams));
  const [events, setEvents] = useState<UserActivityEvent[]>([]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  // сколько страниц текущей выборки показано: у открытой по ссылке выборки — меньше, чем открытые страницы
  const [loadedPages, setLoadedPages] = useState(0);
  const [expandStopped, setExpandStopped] = useState(false);
  const [summary, setSummary] = useState<UserActivitySummary | null>(null);
  const [summaryFailed, setSummaryFailed] = useState(false);
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [savingViews, setSavingViews] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [reloadToken, setReloadToken] = useState(0);
  const latestRequest = useRef(0);
  // выборка, к которой относятся строки на экране: при неудачном обновлении они остаются на месте
  const loadedKey = useRef<string | null>(null);

  const requestKey = JSON.stringify(filters);

  // Адрес и выборка — одно и то же, поэтому синхронизируются одним эффектом: источник тот, кто изменился.
  // Два встречных эффекта перезаписывали бы друг друга, пока адрес меняется при открытой странице (ссылка из карточки).
  const seenRef = useRef<{ address: string | null; filters: ActivityFilters; pages: number }>({ address: null, filters, pages });
  // когда добавлена последняя запись выборки в историю: более быстрые изменения сливаются с ней
  const lastHistoryEntry = useRef(0);
  useEffect(() => {
    const address = searchParams.toString();
    const seen = seenRef.current;
    seenRef.current = { address, filters, pages };
    const write = (next: ActivityFilters, openPages: number, history: 'push' | 'replace'): void => {
      const params = buildActivitySearch(next, openPages);
      // выборка записывается в адрес теми же параметрами, что уходят на сервер
      if (params.toString() === address) return;
      // буквы поиска идут подряд: слитный ввод — одна запись в истории, а не запись на каждую букву
      const now = Date.now();
      const merge = history === 'push' && now - lastHistoryEntry.current < HISTORY_MERGE_MS;
      if (history === 'push' && !merge) lastHistoryEntry.current = now;
      setSearchParams(params, { replace: history !== 'push' || merge });
    };
    if (address === seen.address) {
      // фильтр сменил человек — это запись в истории: «Назад» возвращает прежнюю выборку, «Вперёд» — новую.
      // Число открытых страниц («Показать ещё», урезание по факту) историю не засоряет
      if (seen.filters !== filters) write(filters, pages, 'push');
      else if (seen.pages !== pages) write(filters, pages, 'replace');
      return;
    }
    // изменился адрес: ссылка из карточки события, кнопки «назад», написанный от руки — или наша собственная запись,
    // и тогда выборка уже та же. Нестандартная запись (другой порядок параметров) приводится к канонической.
    const fromAddress = parseActivitySearch(searchParams);
    const openPages = activityPagesFromSearch(searchParams);
    setFiltersState((prev) => (sameActivityFilters(asAddress(prev), fromAddress) ? prev : fromAddress));
    setPages((prev) => (prev === openPages ? prev : openPages));
    write(sameActivityFilters(asAddress(filters), fromAddress) ? filters : fromAddress, openPages, 'replace');
  }, [filters, pages, searchParams, setSearchParams]);

  useEffect(() => {
    const controller = new AbortController();
    const requestId = ++latestRequest.current;
    setLoading(true);
    setExpandStopped(false);
    const timer = window.setTimeout(() => {
      void (async () => {
        try {
          const page = await listUserActivity(filters, { signal: controller.signal });
          if (requestId !== latestRequest.current) return;
          setEvents(page.items);
          setNextCursor(page.next_cursor);
          setLoadedPages(FIRST_PAGE);
          loadedKey.current = requestKey;
          setError(null);
        } catch (err) {
          if (controller.signal.aborted || requestId !== latestRequest.current) return;
          // строки прежней выборки не выдают себя за новую; строки этой выборки остаются, пока чтение не удастся —
          // отказ хранилища не превращает прочитанный журнал в пустой
          if (loadedKey.current !== requestKey) {
            setEvents([]);
            setNextCursor(null);
            setLoadedPages(0);
          }
          // отказ журнала назван его кодом словами интерфейса; иная ошибка — общим текстом
          setError(knownErrorText(apiErrorCode(err)) || t('activity.errorLoad'));
        } finally {
          if (requestId === latestRequest.current) setLoading(false);
        }
      })();
    }, DEBOUNCE_MS);
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
    // filters сериализован в requestKey: эффект зависит от значений, а не от ссылки на объект
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [requestKey, reloadToken]);

  // события ждут хранилища: сводка перечитывается сама, пока очередь не опустеет, — баннер не застревает
  const lagging = (summary?.pending_writes ?? 0) > 0;
  const [summaryTick, setSummaryTick] = useState(0);
  useEffect(() => {
    if (!lagging) return undefined;
    const timer = window.setInterval(() => setSummaryTick((tick) => tick + 1), LAG_POLL_MS);
    return () => window.clearInterval(timer);
  }, [lagging]);
  // запись догнала: список перечитывается один раз, чтобы дождавшиеся события появились и в нём
  const wasLagging = useRef(false);
  useEffect(() => {
    if (wasLagging.current && !lagging) setReloadToken((token) => token + 1);
    wasLagging.current = lagging;
  }, [lagging]);

  useEffect(() => {
    const controller = new AbortController();
    void fetchUserActivitySummary(controller.signal)
      .then((data) => {
        if (controller.signal.aborted) return;
        setSummary(data);
        setSummaryFailed(false);
      })
      // читается временно неудачно (например, хранилище занято событиями, которые ждут записи):
      // последняя сводка остаётся, а страница показывает ошибку — карточки не обнуляются
      .catch(() => { if (!controller.signal.aborted) setSummaryFailed(true); });
    return () => controller.abort();
  }, [reloadToken, summaryTick]);

  // другая выборка начинается с первой страницы
  const setFilters = useCallback((next: ActivityFilters | ((prev: ActivityFilters) => ActivityFilters)) => {
    setFiltersState((prev) => (typeof next === 'function' ? next(prev) : next));
    setPages(FIRST_PAGE);
  }, []);

  // пресет задаёт набор фильтров целиком, поэтому его снятие просто очищает их —
  // иначе «снять галочку» оставляло бы фильтры пресета на месте
  const applyPreset = useCallback((preset: ActivityPreset | null) => {
    setFiltersState(preset ? presetFilters(preset) : {});
    setPages(FIRST_PAGE);
  }, []);

  const resetFilters = useCallback(() => {
    setFiltersState({});
    setPages(FIRST_PAGE);
  }, []);

  const reload = useCallback(() => setReloadToken((token) => token + 1), []);

  const loadMore = useCallback(() => {
    if (!nextCursor || loadingMore) return;
    const requestId = ++latestRequest.current;
    setLoadingMore(true);
    void listUserActivity(filters, { cursor: nextCursor })
      .then((page) => {
        if (requestId !== latestRequest.current) return;
        setEvents((prev) => mergeActivityEvents(prev, page.items, true));
        setNextCursor(page.next_cursor);
        // открытые страницы — часть выборки: адрес их помнит, а у ссылки их не больше, чем было
        const opened = loadedPages + FIRST_PAGE;
        setLoadedPages(opened);
        setPages((target) => Math.max(target, opened));
      })
      .catch((err: unknown) => {
        if (requestId !== latestRequest.current) return;
        setExpandStopped(true);
        message.errorFrom(err, t('activity.errorLoad'));
      })
      .finally(() => { if (requestId === latestRequest.current) setLoadingMore(false); });
  }, [nextCursor, loadingMore, filters, loadedPages, t]);

  // выборка, открытая по ссылке, разворачивается до числа страниц отправителя — теми же запросами, что «Показать ещё»
  useEffect(() => {
    if (loading || loadingMore || expandStopped || loadedPages < FIRST_PAGE || loadedPages >= pages) return;
    if (!nextCursor) {
      // строк меньше, чем было у отправителя: в адресе остаётся то, что действительно открыто
      setPages(loadedPages);
      return;
    }
    loadMore();
  }, [loading, loadingMore, expandStopped, loadedPages, pages, nextCursor, loadMore]);

  const exportCsv = useCallback(async (): Promise<boolean> => {
    setExporting(true);
    try {
      const exported = await exportUserActivityCsv(filters);
      const url = URL.createObjectURL(exported.blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = CSV_FILE_NAME;
      document.body.appendChild(link);
      link.click();
      link.remove();
      URL.revokeObjectURL(url);
      // сервер режет выгрузку до предела строк: обрезанный файл не выдаётся за полный
      if (exported.truncated) {
        message.warning(exported.rows === undefined
          ? t('activity.exportTruncatedUnknown')
          : t('activity.exportTruncated', { rows: new Intl.NumberFormat(i18n.resolvedLanguage).format(exported.rows) }));
      } else {
        message.success(t('activity.exportDone'));
      }
      // выгрузка сама попадает в журнал — обновляем список и сводку
      setReloadToken((token) => token + 1);
      return true;
    } catch (err) {
      // отказ выгрузки — словами и с кодом сервера, по которому отказ находят в журнале приложения,
      // а не сырым JSON тела ответа; текст сервера идёт следом без повторённого кода и целиком
      const code = apiErrorCode(err);
      if (code) {
        message.errorFrom(
          { code, message: serverErrorDetail(err, code) },
          t('activity.errorExportCode', { code }),
          { maxReasonLength: EXPORT_ERROR_TEXT_LIMIT },
        );
      } else {
        message.errorFrom(err, t('activity.errorExport'));
      }
      return false;
    } finally {
      setExporting(false);
    }
  }, [filters, t]);

  // то же включение, что в разделе настроек журнала: применяется сразу и записывается в журнал
  const setViewsEnabled = useCallback(async (enabled: boolean): Promise<void> => {
    setSavingViews(true);
    try {
      await updateUserActivityCategory(PAGE_VIEWS_CATEGORY, { enabled });
      message.success(t('activity.viewsSaved'));
      // переключение меняет сводку и само попадает в журнал — перечитываются и сводка, и список
      setReloadToken((token) => token + 1);
    } catch (err) {
      message.errorFrom(err, t('activity.errorViewsSave'));
    } finally {
      setSavingViews(false);
    }
  }, [t]);

  return {
    events,
    summary,
    loading,
    loadingMore,
    exporting,
    hasMore: Boolean(nextCursor),
    error,
    summaryFailed,
    filters,
    setFilters,
    applyPreset,
    resetFilters,
    reload,
    loadMore,
    exportCsv,
    savingViews,
    setViewsEnabled,
  };
}
