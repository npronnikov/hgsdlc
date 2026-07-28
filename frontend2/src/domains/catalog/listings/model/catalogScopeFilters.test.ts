import { describe, it, expect } from 'vitest';

import {
  CATALOG_SCOPE_OPTIONS,
  DEFAULT_CATALOG_SCOPES,
  appendCatalogScopeParams,
  areCatalogScopesEqual,
  isDefaultCatalogScopeFilter,
  normalizeCatalogScopes,
} from './catalogScopeFilters';

describe('normalizeCatalogScopes', () => {
  it('lower-case + trim + только известные значения', () => {
    expect(normalizeCatalogScopes(['Team', ' ORGANIZATION '])).toEqual(['team', 'organization']);
  });

  it('дедуп', () => {
    expect(normalizeCatalogScopes(['team', 'team', 'organization'])).toEqual(['team', 'organization']);
  });

  it('unknown значения отфильтровываются', () => {
    expect(normalizeCatalogScopes(['team', 'enterprise'])).toEqual(['team']);
  });

  it('пустой/полностью-unknown выбор → дефолт (оба scope)', () => {
    expect(normalizeCatalogScopes([])).toEqual([...DEFAULT_CATALOG_SCOPES]);
    expect(normalizeCatalogScopes(['nope'])).toEqual([...DEFAULT_CATALOG_SCOPES]);
    expect(normalizeCatalogScopes(undefined)).toEqual([...DEFAULT_CATALOG_SCOPES]);
  });

  it('скаляр оборачивается в массив', () => {
    expect(normalizeCatalogScopes('team')).toEqual(['team']);
  });
});

describe('areCatalogScopesEqual', () => {
  it('порядок не важен', () => {
    expect(areCatalogScopesEqual(['team', 'organization'], ['organization', 'team'])).toBe(true);
  });

  it('разные наборы не равны', () => {
    expect(areCatalogScopesEqual(['team'], ['organization'])).toBe(false);
    expect(areCatalogScopesEqual(['team'], ['team', 'organization'])).toBe(false);
  });

  it('пустые наборы эквивалентны дефолту', () => {
    expect(areCatalogScopesEqual([], DEFAULT_CATALOG_SCOPES)).toBe(true);
  });
});

describe('isDefaultCatalogScopeFilter', () => {
  it('true для обоих scope (в любом порядке) и для пустого', () => {
    expect(isDefaultCatalogScopeFilter(['team', 'organization'])).toBe(true);
    expect(isDefaultCatalogScopeFilter(['organization', 'team'])).toBe(true);
    expect(isDefaultCatalogScopeFilter([])).toBe(true);
  });

  it('false для одного scope', () => {
    expect(isDefaultCatalogScopeFilter(['team'])).toBe(false);
    expect(isDefaultCatalogScopeFilter(['organization'])).toBe(false);
  });
});

describe('appendCatalogScopeParams', () => {
  it('дефолт (оба) — параметр scope не добавляется', () => {
    const params = appendCatalogScopeParams(new URLSearchParams(), ['team', 'organization']);
    expect(params.toString()).toBe('');
  });

  it('только team — один scope=team', () => {
    const params = appendCatalogScopeParams(new URLSearchParams(), ['team']);
    expect(params.getAll('scope')).toEqual(['team']);
  });

  it('явный оба через append не дублирует (дефолт = ничего)', () => {
    const params = appendCatalogScopeParams(new URLSearchParams(), ['organization', 'team']);
    expect(params.toString()).toBe('');
  });

  it('сохраняет уже добавленные параметры', () => {
    const params = new URLSearchParams();
    params.set('search', 'foo');
    appendCatalogScopeParams(params, ['organization']);
    expect(params.toString()).toBe('search=foo&scope=organization');
  });
});

describe('options', () => {
  it('CATALOG_SCOPE_OPTIONS = team/organization', () => {
    expect(CATALOG_SCOPE_OPTIONS).toEqual([
      { value: 'team', label: 'Team' },
      { value: 'organization', label: 'Organization' },
    ]);
  });
});
