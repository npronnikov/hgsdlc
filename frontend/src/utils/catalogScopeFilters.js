export const CATALOG_SCOPE_OPTIONS = [
  { value: 'team', label: 'Team' },
  { value: 'organization', label: 'Organization' },
];

export const DEFAULT_CATALOG_SCOPE_FILTERS = CATALOG_SCOPE_OPTIONS.map((option) => option.value);

const CATALOG_SCOPE_VALUES = new Set(DEFAULT_CATALOG_SCOPE_FILTERS);

export const normalizeCatalogScopes = (values) => {
  const rawValues = Array.isArray(values) ? values : [values];
  const scopes = rawValues
    .map((value) => String(value || '').trim().toLowerCase())
    .filter((value) => CATALOG_SCOPE_VALUES.has(value));
  const uniqueScopes = Array.from(new Set(scopes));
  return uniqueScopes.length > 0 ? uniqueScopes : DEFAULT_CATALOG_SCOPE_FILTERS;
};

export const areCatalogScopesEqual = (left, right) => {
  const leftScopes = normalizeCatalogScopes(left);
  const rightScopes = normalizeCatalogScopes(right);
  return leftScopes.length === rightScopes.length
    && leftScopes.every((scope) => rightScopes.includes(scope));
};

export const isDefaultCatalogScopeFilter = (scopes) => (
  areCatalogScopesEqual(scopes, DEFAULT_CATALOG_SCOPE_FILTERS)
);

export const appendCatalogScopeParams = (params, scopes) => {
  const normalizedScopes = normalizeCatalogScopes(scopes);
  if (!isDefaultCatalogScopeFilter(normalizedScopes)) {
    normalizedScopes.forEach((scope) => params.append('scope', scope));
  }
  return params;
};
