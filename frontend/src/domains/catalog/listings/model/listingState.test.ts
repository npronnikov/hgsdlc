import { describe, it, expect } from 'vitest';

import {
  PAGE_LIMIT_DEFAULT,
  LIFECYCLE_STATUS_ACTIVE,
  DEFAULT_CODING_AGENTS,
  areFiltersEqual,
  buildQuery,
  emptyFilters,
  mergePage,
  normalizeAgent,
  normalizeOptional,
} from './listingState';
import type { CatalogFilters, CatalogItem, CatalogListResult } from './types';

const BOTH = ['team', 'organization'];

const item = (id: string): CatalogItem => ({
  id,
  name: id,
  description: '',
  codingAgent: null,
  teamCode: null,
  scope: null,
  platformCode: null,
  tags: [],
  status: null,
  lifecycleStatus: null,
  version: null,
  canonical: null,
});

const page = (items: CatalogItem[], next_cursor: string | null): CatalogListResult<CatalogItem> => ({
  items,
  next_cursor,
});

describe('buildQuery', () => {
  it('empty filters + null cursor -> empty query (scope-дефолт опускается)', () => {
    expect(buildQuery(emptyFilters(), null)).toEqual({});
  });

  it('serializes search(trim)/codingAgent/scope/cursor', () => {
    const filters: CatalogFilters = { search: '  foo ', codingAgent: 'Claude', scopes: ['team'] };
    expect(buildQuery(filters, 'abc')).toEqual({
      search: 'foo',
      codingAgent: 'Claude',
      scope: ['team'],
      cursor: 'abc',
    });
  });

  it('both scope (дефолт) опускается; blank search опускается; null cursor опускается', () => {
    expect(buildQuery({ search: '   ', codingAgent: 'qwen', scopes: BOTH }, null)).toEqual({
      codingAgent: 'qwen',
    });
  });

  it('falsy codingAgent опускается; дефолт scope опускается', () => {
    expect(buildQuery({ search: 'x', codingAgent: null, scopes: BOTH }, 'c1')).toEqual({
      search: 'x',
      cursor: 'c1',
    });
  });

  it('organization-only scope -> scope=[organization]', () => {
    expect(buildQuery({ search: '', codingAgent: null, scopes: ['organization'] }, null)).toEqual({
      scope: ['organization'],
    });
  });
});

describe('mergePage', () => {
  it('appends new items and passes next_cursor through', () => {
    const res = mergePage([item('a')], page([item('b')], 'c1'));
    expect(res.items.map((i) => i.id)).toEqual(['a', 'b']);
    expect(res.next_cursor).toBe('c1');
  });

  it('null next_cursor stays null', () => {
    const res = mergePage([item('a')], page([], null));
    expect(res.next_cursor).toBeNull();
    expect(res.items.map((i) => i.id)).toEqual(['a']);
  });

  it('dedups by id keeping first occurrence (prev wins)', () => {
    const res = mergePage([item('a'), item('b')], page([item('b'), item('c')], null));
    expect(res.items.map((i) => i.id)).toEqual(['a', 'b', 'c']);
  });
});

describe('filter helpers', () => {
  it('emptyFilters shape: scopes = оба (дефолт)', () => {
    expect(emptyFilters()).toEqual({ search: '', codingAgent: null, scopes: BOTH });
  });

  it('normalizeOptional / normalizeAgent', () => {
    expect(normalizeOptional('  ')).toBeNull();
    expect(normalizeOptional(' x ')).toBe('x');
    expect(normalizeOptional(null)).toBeNull();
    expect(normalizeAgent('  Claude ')).toBe('claude');
    expect(normalizeAgent(undefined)).toBeNull();
  });

  it('areFiltersEqual учитывает scopes', () => {
    const a: CatalogFilters = { search: 'x', codingAgent: 'qwen', scopes: ['team'] };
    const b: CatalogFilters = { search: 'x', codingAgent: 'qwen', scopes: ['team'] };
    const c: CatalogFilters = { search: 'x', codingAgent: 'qwen', scopes: BOTH };
    expect(areFiltersEqual(a, b)).toBe(true);
    expect(areFiltersEqual(a, c)).toBe(false);
  });

  it('areFiltersEqual: порядок scopes не важен', () => {
    const a: CatalogFilters = { search: '', codingAgent: null, scopes: ['team', 'organization'] };
    const b: CatalogFilters = { search: '', codingAgent: null, scopes: ['organization', 'team'] };
    expect(areFiltersEqual(a, b)).toBe(true);
  });
});

describe('constants (дословный порт source)', () => {
  it('PAGE_LIMIT_DEFAULT = 12', () => {
    expect(PAGE_LIMIT_DEFAULT).toBe(12);
  });
  it('LIFECYCLE_STATUS_ACTIVE = active', () => {
    expect(LIFECYCLE_STATUS_ACTIVE).toBe('active');
  });
  it('DEFAULT_CODING_AGENTS', () => {
    expect([...DEFAULT_CODING_AGENTS]).toEqual(['claude', 'qwen', 'gigacode', 'codex', 'opencode']);
  });
});
