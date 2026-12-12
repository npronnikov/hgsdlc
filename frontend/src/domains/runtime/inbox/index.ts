/**
 * Витрина inbox. Перенос frontend/src/pages/GatesInbox.jsx (1:1).
 * Структура домена:
 *   - ui/GatesInboxPage: список гейтов оператора с фильтрами (search/status/kind/role)
 *     и сводными карточками. data-testid: gates-inbox-search, gates-inbox-row.
 *   - api/gatesInboxApi: машинная граница api (R5): /gates/inbox + /runs + /projects.
 *   - hooks: пусто (вся state-логика живёт в UI, как в v1).
 */

export { GatesInboxPage, default as GatesInboxPageDefault } from './ui/GatesInboxPage';

export {
  fetchGatesInbox,
  fetchGatesInboxRuns,
  fetchGatesInboxProjects,
} from './api';

export { useGateNotifications } from './hooks/useGateNotifications';
