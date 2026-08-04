/**
 * Витрина lib-слоя домена catalog. Реэкспортирует чистые функции и типы,
 * используемые как внутри catalog (относительными путями), так и снаружи.
 */

export {
  TEAM_SCOPE,
  ORGANIZATION_SCOPE,
  type CatalogScope,
  applyCatalogIdInput,
  applyCatalogScopeChange,
  isTeamScope,
  isOrganizationScope,
} from './catalogIdScope';

export {
  type CatalogVersionEntry as GuardVersionEntry,
  type CatalogPublishChannel,
  hasPublishedOrganizationConflict,
  buildOrganizationReplacementConfirmText,
  publishChannelForScope,
  publishesDirectly,
  requiresPullRequest,
  shouldCheckOrganizationConflictOnPublish,
} from './catalogPublishGuard';

export {
  DEFAULT_VERSION,
  type MajorMinor,
  parseMajorMinor,
  compareVersions,
  nextMajorVersion,
  nextMinorVersion,
} from './versionMath';

export {
  type SplitFrontmatterResult,
  splitMarkdownFrontmatter,
  extractFrontmatterId,
} from './frontmatter';
