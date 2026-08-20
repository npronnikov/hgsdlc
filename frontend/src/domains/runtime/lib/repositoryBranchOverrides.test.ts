/**
 * Пины фильтра branch-оверрайдов для launch-body (run-launch + schedule):
 *   - в body попадают только alias'ы из selectedAliases, ключи/значения тримятся;
 *   - пустой результат → {} (ключ repository_branch_overrides не добавляется).
 */
import { describe, expect, it } from 'vitest';
import { buildRepositoryBranchOverrides } from './repositoryBranchOverrides';

describe('buildRepositoryBranchOverrides', () => {
  it('keeps only overrides for selected aliases, trimming keys and branches', () => {
    expect(
      buildRepositoryBranchOverrides(
        { backend: 'feat/b', ' legacy ': '  feat/l  ', frontend: 'feat/f' },
        ['backend', 'legacy'],
      ),
    ).toEqual({ repository_branch_overrides: { backend: 'feat/b', legacy: 'feat/l' } });
  });

  it('returns empty object when nothing survives the filter', () => {
    expect(buildRepositoryBranchOverrides({ backend: 'feat/b' }, ['frontend'])).toEqual({});
    expect(buildRepositoryBranchOverrides(undefined, ['backend'])).toEqual({});
    expect(buildRepositoryBranchOverrides({ backend: '   ' }, ['backend'])).toEqual({});
    expect(buildRepositoryBranchOverrides({ backend: 'feat/b' }, undefined)).toEqual({});
    expect(buildRepositoryBranchOverrides({}, [])).toEqual({});
  });
});
