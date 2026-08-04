export {
  useRequests,
  type UseRequestsResult,
} from './useRequests';
// Re-export UI-нуждам (options + row-тип), чтобы requests/ui не лез напрямую в api-слой.
// Барьер 'import/no-restricted-paths' запрещает ui→api; здесь же hooks→api разрешён.
export {
  STATUS_OPTIONS,
  type PublicationRequestRow,
} from '../api/requestsApi';
