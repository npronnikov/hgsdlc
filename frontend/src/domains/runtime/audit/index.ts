/**
 * Витрина audit. Перенос frontend/src/pages/AuditRuntime.jsx + AuditAgent.jsx +
 * AuditReview.jsx (1:1). Структура домена:
 *   - ui/AuditRuntimePage: полный audit-журнал прогона (все actor_type), с фильтром event_type
 *   - ui/AuditAgentPage:   audit только агента (actor_type==='agent'), фильтр по node_id
 *   - ui/AuditReviewPage:  review-события (gate_approved/gate_rework_requested), без фильтра
 *   - api/auditApi:        машинная граница api (R5): /runs/{id}/audit
 *   - hooks:               useRunAuditEvents (загрузка /runs/{id}/audit), useAuditLastRunId
 */

export { AuditRuntimePage, default as AuditRuntimePageDefault } from './ui/AuditRuntimePage';
export { AuditAgentPage, default as AuditAgentPageDefault } from './ui/AuditAgentPage';
export { AuditReviewPage, default as AuditReviewPageDefault } from './ui/AuditReviewPage';

export { type AuditEvent, fetchRunAuditEvents } from './api';
