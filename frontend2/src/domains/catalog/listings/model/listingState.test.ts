import { describe, it, expect } from 'vitest';

import {
  PAGE_LIMIT_DEFAULT,
  LIFECYCLE_STATUS_ACTIVE,
  STATUS_OPTIONS,
  DEFAULT_CODING_AGENTS,
  areFiltersEqual,
  buildQuery,
  emptyFilters,
  mergePage,
  normalizeAgent,
  normalizeOptional,
} from './listingState';
import type { CatalogFilters, CatalogItem, CatalogListResult } from './types';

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
  it('empty filters + null cursor -> empty query', () => {
    expect(buildQuery(emptyFilters(), null)).toEqual({});
  });

  it('serializes search(trim)/codingAgent/status/cursor', () => {
    const filters: CatalogFilters = { search: '  foo ', codingAgent: 'Claude', status: 'draft' };
    expect(buildQuery(filters, 'abc')).toEqual({
      search: 'foo',
      codingAgent: 'Claude',
      status: 'draft',
      cursor: 'abc',
    });
  });

  it('blank search omitted; null cursor omitted', () => {
    expect(buildQuery({ search: '   ', codingAgent: 'qwen', status: null }, null)).toEqual({
      codingAgent: 'qwen',
    });
  });

  it('falsy codingAgent/status omitted', () => {
    expect(buildQuery({ search: 'x', codingAgent: null, status: '' }, 'c1')).toEqual({
      search: 'x',
      cursor: 'c1',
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
  it('emptyFilters shape', () => {
    expect(emptyFilters()).toEqual({ search: '', codingAgent: null, status: null });
  });

  it('normalizeOptional / normalizeAgent', () => {
    expect(normalizeOptional('  ')).toBeNull();
    expect(normalizeOptional(' x ')).toBe('x');
    expect(normalizeOptional(null)).toBeNull();
    expect(normalizeAgent('  Claude ')).toBe('claude');
    expect(normalizeAgent(undefined)).toBeNull();
  });

  it('areFiltersEqual', () => {
    const a: CatalogFilters = { search: 'x', codingAgent: 'qwen', status: 'draft' };
    const b: CatalogFilters = { search: 'x', codingAgent: 'qwen', status: 'draft' };
    const c: CatalogFilters = { search: 'x', codingAgent: 'qwen', status: null };
    expect(areFiltersEqual(a, b)).toBe(true);
    expect(areFiltersEqual(a, c)).toBe(false);
  });
});

describe('constants (дословный порт source)', () => {
  it('PAGE_LIMIT_DEFAULT = 12', () => {
    expect(PAGE_LIMIT_DEFAULT).toBe(12);
  });
  it('LIFECYCLE_STATUS_ACTIVE = active', () => {
    expect(LIFECYCLE_STATUS_ACTIVE).toBe('active');
  });
  it('STATUS_OPTIONS + DEFAULT_CODING_AGENTS', () => {
    expect([...STATUS_OPTIONS]).toEqual(['published', 'draft']);
    expect([...DEFAULT_CODING_AGENTS]).toEqual(['claude', 'qwen', 'gigacode', 'codex', 'opencode']);
  });
});
