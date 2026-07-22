const KNOWN_CATALOG_SCOPES = new Set(['team', 'organization']);

export function getCatalogScopeName(scope) {
  const normalized = String(scope || '').trim().toLowerCase();
  return KNOWN_CATALOG_SCOPES.has(normalized) ? normalized : 'unknown';
}

export function getCatalogScopeCardClass(scope) {
  return `scope-${getCatalogScopeName(scope)}`;
}
