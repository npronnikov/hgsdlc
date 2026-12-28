/**
 * useUserActivity — журнал действий: страница событий (постраничное листание, как в списке
 * запусков), сводка, фильтры, пресеты, выгрузка CSV и включение записи просмотров.
 *
 * Граница ui→api: хук ходит только через api/. Запрос дебаунсится 250 мс и
 * отменяется при смене фильтров; устаревшие ответы отбрасываются по номеру запроса.
 *
 * Фильтры выборки и номер страницы живут в адресе страницы: ссылку можно передать,
 * перезагрузка её не теряет, а ссылка из карточки события меняет выборку. Размер страницы —
 * состояние страницы, как в списке запусков.
 *
 * Журнал без контекста: администратору без роли аудитора сервер отдаёт только факт записи событий
 * и закрывает ему фильтры контекста. Такой читатель узнаётся по роли до первого запроса, а правду
 * о режиме говорит сервер (`masked` у страницы): фильтры контекста не посылаются, даже если они
 * пришли ссылкой.
 */
import { useCallback, useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { apiErrorCode, i18n, isAuditor, knownErrorText, message, serverErrorDetail, useAuth } from '@shared/index';
import {
  exportUserActivityCsv,
  fetchUserActivityEvent,
  fetchUserActivitySummary,
  listUserActivity,
  searchUserActivityActors,
  updateUserActivityCategory,
  USER_ACTORS_LIMIT,
} from '../api';
import {
  ACTIVITY_PAGE_SIZE,
  FIRST_PAGE,
  activityPageFromSearch,
  buildActivitySearch,
  parseActivitySearch,
  presetFilters,
  sameActivityFilters,
  withoutContextFilters,
  type ActivityFilters,
  type ActivityPreset,
  type UserActivityActor,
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

/**
 * Фильтры из адреса в том виде, в каком их читает данный читатель: тому, кто видит только факт записи,
 * фильтры контекста не достаются — с ними первый же запрос получил бы 403.
 */
function readFilters(searchParams: URLSearchParams, masked: boolean): ActivityFilters {
  const filters = parseActivitySearch(searchParams);
  return masked ? withoutContextFilters(filters) : filters;
}

export interface UseUserActivityResult {
  // data
  events: UserActivityEvent[];
  summary: UserActivitySummary | null;
  loading: boolean;
  exporting: boolean;
  error: string | null;
  /** сводка не прочиталась; `summary` — последняя полученная, если она была */
  summaryFailed: boolean;
  /**
   * журнал без контекста: читатель — не аудитор (роль известна до первого запроса) или сервер так сказал
   * (`masked` у страницы). Кто и над чем действовал, откуда и что изменилось — скрыто; свободный поиск
   * и фильтры контекста сервер закрыл, поэтому они не показываются и не посылаются
   */
  masked: boolean;
  /** листание — как в списке запусков: номер страницы с единицы, размер страницы и общее число строк выборки */
  page: number;
  pageSize: number;
  total: number;
  /** пагинатор передал новый номер страницы (с единицы) и, быть может, новый размер */
  onPageChange: (page: number, pageSize: number) => void;
  // filters
  filters: ActivityFilters;
  setFilters: (next: ActivityFilters | ((prev: ActivityFilters) => ActivityFilters)) => void;
  applyPreset: (preset: ActivityPreset | null) => void;
  // actions
  resetFilters: () => void;
  reload: () => void;
  exportCsv: () => Promise<boolean>;
  /** переключатель записи просмотров отправляет изменение */
  savingViews: boolean;
  setViewsEnabled: (enabled: boolean) => Promise<void>;
}

export function useUserActivity(): UseUserActivityResult {
  const { t } = useTranslation();
  const { user } = useAuth();
  const [searchParams, setSearchParams] = useSearchParams();
  /**
   * Режим без контекста: администратор без роли аудитора видит только факт записи событий. Роль известна
   * до первого запроса — поиск не показывается, фильтры контекста не посылаются; а источник правды — сервер:
   * страница с `masked` включает режим и тогда, когда роль о нём молчит (роль изменили при живой сессии).
   */
  const [serverMasked, setServerMasked] = useState(false);
  const masked = serverMasked || !isAuditor(user);
  const [filters, setFiltersState] = useState<ActivityFilters>(() => readFilters(searchParams, masked));
  // номер страницы выборки с единицы — тот, что в адресе; первая страница в адрес не пишется
  const [page, setPage] = useState(() => activityPageFromSearch(searchParams));
  // размер страницы — состояние страницы, как в списке запусков: в адрес не пишется
  const [pageSize, setPageSize] = useState(ACTIVITY_PAGE_SIZE);
  const [events, setEvents] = useState<UserActivityEvent[]>([]);
  const [total, setTotal] = useState(0);
  const [summary, setSummary] = useState<UserActivitySummary | null>(null);
  const [summaryFailed, setSummaryFailed] = useState(false);
  const [loading, setLoading] = useState(true);
  const [exporting, setExporting] = useState(false);
  const [savingViews, setSavingViews] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [reloadToken, setReloadToken] = useState(0);
  const latestRequest = useRef(0);
  // выборка, к которой относятся строки на экране: при неудачном обновлении они остаются на месте
  const loadedKey = useRef<string | null>(null);

  const requestKey = JSON.stringify(filters);
  // окно той же выборки: другая страница или размер читаются без паузы, которую держит ввод фильтра
  const windowKey = JSON.stringify([page, pageSize]);
  const lastScheduled = useRef<string | null>(null);

  // режим включился, когда фильтры контекста уже были в состоянии (о них сказал сервер, а не роль):
  // они снимаются, и выборка перечитывается уже без них
  useEffect(() => {
    if (!masked) return;
    setFiltersState((prev) => {
      const next = withoutContextFilters(prev);
      return sameActivityFilters(prev, next) ? prev : next;
    });
  }, [masked]);

  // Адрес и выборка — одно и то же, поэтому синхронизируются одним эффектом: источник тот, кто изменился.
  // Два встречных эффекта перезаписывали бы друг друга, пока адрес меняется при открытой странице (ссылка из карточки).
  const seenRef = useRef<{ address: string | null; filters: ActivityFilters; page: number }>({ address: null, filters, page });
  // когда добавлена последняя запись выборки в историю: более быстрые изменения сливаются с ней
  const lastHistoryEntry = useRef(0);
  useEffect(() => {
    const address = searchParams.toString();
    const seen = seenRef.current;
    seenRef.current = { address, filters, page };
    const write = (next: ActivityFilters, toPage: number, history: 'push' | 'replace'): void => {
      const params = buildActivitySearch(next, toPage);
      // выборка записывается в адрес теми же параметрами, что уходят на сервер
      if (params.toString() === address) return;
      // буквы поиска идут подряд: слитный ввод — одна запись в истории, а не запись на каждую букву
      const now = Date.now();
      const merge = history === 'push' && now - lastHistoryEntry.current < HISTORY_MERGE_MS;
      if (history === 'push' && !merge) lastHistoryEntry.current = now;
      setSearchParams(params, { replace: history !== 'push' || merge });
    };
    // адрес читается так, как его читает этот читатель: в режиме без контекста фильтры контекста ссылки сняты
    const fromAddress = readFilters(searchParams, masked);
    // их снял сам режим, а не человек (чужая ссылка): такая перемена адреса заменяет запись, а не добавляет новую
    const stripped = !sameActivityFilters(parseActivitySearch(searchParams), fromAddress);
    if (address === seen.address) {
      // фильтр сменил человек — это запись в истории: «Назад» возвращает прежнюю выборку, «Вперёд» — новую.
      // Переход на другую страницу ту же запись адреса лишь заменяет
      if (seen.filters !== filters) write(filters, page, stripped ? 'replace' : 'push');
      else if (seen.page !== page) write(filters, page, 'replace');
      return;
    }
    // изменился адрес: ссылка из карточки события, кнопки «назад», написанный от руки — или наша собственная запись,
    // и тогда выборка уже та же. Нестандартная запись (другой порядок параметров) приводится к канонической.
    const target = activityPageFromSearch(searchParams);
    setFiltersState((prev) => (sameActivityFilters(asAddress(prev), fromAddress) ? prev : fromAddress));
    setPage((prev) => (prev === target ? prev : target));
    write(sameActivityFilters(asAddress(filters), fromAddress) ? filters : fromAddress, target, 'replace');
  }, [filters, page, searchParams, setSearchParams, masked]);

  useEffect(() => {
    const controller = new AbortController();
    const requestId = ++latestRequest.current;
    // другая страница той же выборки читается сразу: пауза нужна вводу фильтра, а не листанию
    const delay = lastScheduled.current === requestKey ? 0 : DEBOUNCE_MS;
    lastScheduled.current = requestKey;
    setLoading(true);
    const timer = window.setTimeout(() => {
      void (async () => {
        try {
          const result = await listUserActivity(filters, { page: page - 1, size: pageSize, signal: controller.signal });
          if (requestId !== latestRequest.current) return;
          setEvents(result.items);
          setTotal(result.total ?? result.items.length);
          loadedKey.current = requestKey;
          setError(null);
          // сервер — источник правды о режиме: строка без контекста включает его и тогда, когда роль о нём молчит
          setServerMasked(result.masked === true);
          // выборка стала короче, чем номер страницы (очистка по сроку, изменившиеся строки) — как в списке
          // запусков, страница возвращается к первой
          if (!result.items.length && (result.total ?? 0) > 0 && page > FIRST_PAGE) setPage(FIRST_PAGE);
        } catch (err) {
          if (controller.signal.aborted || requestId !== latestRequest.current) return;
          // сервер закрыл читателю фильтры контекста (403 forbidden), а роль о нём этого не говорила: он видит
          // только факт записи. О режиме говорит сам отказ — фильтры снимаются эффектом выше, и выборка
          // читается заново уже без них, без баннера об ошибке
          if (apiErrorCode(err) === 'forbidden' && !masked && !sameActivityFilters(filters, withoutContextFilters(filters))) {
            setServerMasked(true);
            return;
          }
          // строки прежней выборки не выдают себя за новую; строки этой выборки остаются, пока чтение не удастся —
          // отказ хранилища не превращает прочитанный журнал в пустой
          if (loadedKey.current !== requestKey) {
            setEvents([]);
            setTotal(0);
          }
          // отказ журнала назван его кодом словами интерфейса; иная ошибка — общим текстом
          setError(knownErrorText(apiErrorCode(err)) || t('activity.errorLoad'));
        } finally {
          if (requestId === latestRequest.current) setLoading(false);
        }
      })();
    }, delay);
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
    // filters сериализован в requestKey: эффект зависит от значений, а не от ссылки на объект
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [requestKey, windowKey, reloadToken]);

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

  // другая выборка начинается с первой страницы; тому, кто видит только факт записи, фильтры контекста не достаются
  const setFilters = useCallback((next: ActivityFilters | ((prev: ActivityFilters) => ActivityFilters)) => {
    setFiltersState((prev) => {
      const applied = typeof next === 'function' ? next(prev) : next;
      return masked ? withoutContextFilters(applied) : applied;
    });
    setPage(FIRST_PAGE);
  }, [masked]);

  // пресет задаёт набор фильтров целиком, поэтому его снятие просто очищает их —
  // иначе «снять галочку» оставляло бы фильтры пресета на месте
  const applyPreset = useCallback((preset: ActivityPreset | null) => {
    setFiltersState(preset ? presetFilters(preset) : {});
    setPage(FIRST_PAGE);
  }, []);

  const resetFilters = useCallback(() => {
    setFiltersState({});
    setPage(FIRST_PAGE);
  }, []);

  const reload = useCallback(() => setReloadToken((token) => token + 1), []);

  // пагинатор antd называет страницу с единицы; при смене размера он сам подбирает номер страницы
  const onPageChange = useCallback((nextPage: number, nextSize: number) => {
    setPage(nextPage);
    setPageSize(nextSize);
  }, []);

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
      } else if (exported.masked) {
        // файл без контекста и данных: сообщение об успехе не выдаёт его за полную выгрузку
        message.success(t('activity.exportDoneMasked'));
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
    exporting,
    error,
    summaryFailed,
    masked,
    page,
    pageSize,
    total,
    onPageChange,
    filters,
    setFilters,
    applyPreset,
    resetFilters,
    reload,
    exportCsv,
    savingViews,
    setViewsEnabled,
  };
}

/** Пауза подсказок фильтра по пользователю: запрос уходит, когда ввод остановился. */
const ACTOR_DEBOUNCE_MS = 300;
/** Введённый текст короче двух знаков не ищут: такое начало подходит слишком многим. Пустой ввод — не поиск, а недавние субъекты. */
const ACTOR_MIN_CHARS = 2;

export interface UseActivityActorsResult {
  /** субъекты, чьё имя или логин содержит введённый текст; с пустым вводом — недавние субъекты журнала */
  actors: UserActivityActor[];
  actorsLoading: boolean;
  /** введённый текст подсказок */
  actorQuery: string;
  setActorQuery: (query: string) => void;
  /** фильтр получил фокус: с пустым вводом подсказки — недавние субъекты, их читает сервер по пустому поиску */
  loadRecentActors: () => void;
}

/**
 * Подсказки фильтра по пользователю: запрос уходит через 300 мс после ввода и отменяется новым вводом.
 * Пустой ввод ищется, только когда фильтр уже в фокусе (недавние субъекты — сервер отвечает и на пустой `q`);
 * введённый текст короче двух знаков не ищут — такое начало подходит слишком многим.
 */
export function useActivityActors(enabled: boolean): UseActivityActorsResult {
  const [actorQuery, setActorQuery] = useState('');
  const [actors, setActors] = useState<UserActivityActor[]>([]);
  const [actorsLoading, setActorsLoading] = useState(false);
  // фильтр уже получили фокусом: с тех пор пустой ввод — запрос недавних субъектов
  const [focused, setFocused] = useState(false);
  const text = actorQuery.trim();
  const searchable = enabled && (text === '' ? focused : text.length >= ACTOR_MIN_CHARS);
  useEffect(() => {
    if (!searchable) {
      setActors([]);
      setActorsLoading(false);
      return undefined;
    }
    const controller = new AbortController();
    setActorsLoading(true);
    const timer = window.setTimeout(() => {
      void searchUserActivityActors(text, USER_ACTORS_LIMIT, controller.signal)
        .then((data) => { if (!controller.signal.aborted) setActors(data); })
        // подсказки — помощь, а не данные страницы: отказ оставляет список пустым
        .catch(() => { if (!controller.signal.aborted) setActors([]); })
        .finally(() => { if (!controller.signal.aborted) setActorsLoading(false); });
    }, ACTOR_DEBOUNCE_MS);
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [searchable, text]);
  const loadRecentActors = useCallback((): void => setFocused(true), []);
  return { actors, actorsLoading, actorQuery, setActorQuery, loadRecentActors };
}

/** Карточка события: `idle` — номера строки нет (журнал без контекста) и запроса не было. */
export type ActivityCardState =
  | { status: 'idle' }
  | { status: 'loading' }
  | { status: 'ready'; card: UserActivityEvent }
  | { status: 'missing' }
  | { status: 'failed' };

/** Карточка по номеру строки читается один раз на каждое открытие; «Повторить» читает тот же номер заново. */
export function useActivityEventCard(seq: number | null): { state: ActivityCardState; retry: () => void } {
  const [state, setState] = useState<ActivityCardState>({ status: 'idle' });
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    if (seq === null) {
      setState({ status: 'idle' });
      return undefined;
    }
    const controller = new AbortController();
    setState({ status: 'loading' });
    void fetchUserActivityEvent(seq, controller.signal)
      .then((card) => { if (!controller.signal.aborted) setState({ status: 'ready', card }); })
      // not_found — строки больше нет (очистка по сроку): это не сбой, и повторять нечего
      .catch((err: unknown) => {
        if (controller.signal.aborted) return;
        setState(apiErrorCode(err) === 'not_found' ? { status: 'missing' } : { status: 'failed' });
      });
    return () => controller.abort();
  }, [seq, attempt]);
  const retry = useCallback((): void => setAttempt((value) => value + 1), []);
  return { state, retry };
}
