/**
 * Правило публикации каталога (команда / общий). Чистые функции и типы, БЕЗ React/api.
 *
 * Порт из frontend/src/utils/catalogPublishGuard.js (чистые части):
 *   - hasPublishedOrganizationConflict — детектор конфликта с опубликованной org-версией;
 *   - buildOrganizationReplacementConfirmText — сборка текста (Modal-обёртка confirmOrganizationReplacement
 *     остаётся в ui-слое — она использует antd Modal/Promise).
 *
 * Плюс канал публикации, выведенный из сообщений source
 * (useFlowEditor.js:1027, SkillEditor.jsx:642 + deprecation-модал Flows/Skills/Subagents):
 *   team scope → публикуется напрямую в БД ("Published");
 *   organization/общий → через Pull Request ("Publication requested").
 */

import { isTeamScope } from './catalogIdScope';

/** Элемент списка версий (для hasPublishedOrganizationConflict). */
export interface CatalogVersionEntry {
  status?: string | null;
  scope?: string | null;
}

/** Канал публикации каталога. */
export type CatalogPublishChannel = 'db' | 'pull-request';

/**
 * Порт hasPublishedOrganizationConflict — PURE.
 * true, если среди версий есть опубликованная (status=published) с scope=organization.
 * Source: utils/catalogPublishGuard.js (дефолт scope при отсутствии — 'organization').
 */
export function hasPublishedOrganizationConflict(
  versions: ReadonlyArray<CatalogVersionEntry>,
): boolean {
  return versions.some((entry) => {
    const status = String(entry?.status ?? '').toLowerCase();
    const scope = String(entry?.scope ?? 'organization').toLowerCase();
    return status === 'published' && scope === 'organization';
  });
}

/**
 * Порт buildOrganizationReplacementConfirmText — PURE.
 * Текст предупреждения о замене опубликованной org-версии при публикации team-копии с тем же id.
 */
export function buildOrganizationReplacementConfirmText(
  entityLabel: string,
  entityId: string,
): string {
  return `A published organization ${entityLabel} with ID "${entityId}" already exists. Publishing the team ${entityLabel} with the same ID may replace it as the current catalog version. Continue?`;
}

/**
 * Канал публикации по scope (правило "команда/общий"):
 *   team → 'db' (direct, "Published"); иначе → 'pull-request' ("Publication requested").
 */
export function publishChannelForScope(
  scope: string | null | undefined,
): CatalogPublishChannel {
  return isTeamScope(scope) ? 'db' : 'pull-request';
}

/** true, если ресурс публикуется напрямую в БД (team scope). */
export function publishesDirectly(scope: string | null | undefined): boolean {
  return publishChannelForScope(scope) === 'db';
}

/** true, если ресурс публикуется через Pull Request (organization/общий). */
export function requiresPullRequest(scope: string | null | undefined): boolean {
  return publishChannelForScope(scope) === 'pull-request';
}

/**
 * Условие проверки конфликта с опубликованной org-версией перед publish.
 * Порт source: useFlowEditor.js:938, SkillEditor.jsx:566
 *   (publish && scope === 'team' && !replacementConfirmed).
 *
 * Примечание: SubagentEditor.jsx:281 использует другое условие (publish && scope === 'organization');
 * это editor-specific расхождение source — здесь зафиксирован доминирующий flow/skill-вариант.
 */
export function shouldCheckOrganizationConflictOnPublish(args: {
  publish: boolean;
  scope: string | null | undefined;
  replacementConfirmed: boolean;
}): boolean {
  return args.publish && isTeamScope(args.scope) && !args.replacementConfirmed;
}
