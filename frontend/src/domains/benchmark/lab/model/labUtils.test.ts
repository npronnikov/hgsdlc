import { describe, it, expect } from 'vitest';
import type { TFunction } from 'i18next';

// Stub t: returns the key (ignores options) so tests verify branch selection.
const t = ((key: string) => key) as unknown as TFunction;

import { formatBenchmarkVerdictLabel, verdictColor } from '../../lib/benchmarkLabFormat';
import { detectLanguage } from '@shared/lib/detectLanguage';
import {
  benchmarkRunStatusColor,
  formatBytes,
  formatNoArtifactLabel,
  formatWithoutArtifactShort,
  isCommentForRun,
  isFileDifferent,
  normalizeLineComments,
  parseLineCommentsJson,
  parseMajor,
  resolveEffectiveVersionId,
  resolveReadableVersion,
  resolveVersionLabelById,
  shortId,
  toLineCommentsJson,
  toTreeData,
} from './labUtils';
import type { LabResultFile, LabSkillVersion } from './types';

describe('benchmarkLabFormat helpers', () => {
  it('formatBenchmarkVerdictLabel with/without artifact B', () => {
    expect(formatBenchmarkVerdictLabel('SKILL_USEFUL', { artifact_id_b: 'b', artifact_id: 'A1' }, t)).toBe('benchmark.verdictRunABetter');
    expect(formatBenchmarkVerdictLabel('SKILL_USEFUL', {}, t)).toBe('benchmark.verdictSkillUseful');
    expect(formatBenchmarkVerdictLabel('NEUTRAL', {}, t)).toBe('benchmark.verdictNeutralSkip');
    expect(formatBenchmarkVerdictLabel(null, {}, t)).toBe('—');
  });

  it('verdictColor / benchmarkRunStatusColor', () => {
    expect(verdictColor('SKILL_USEFUL')).toBe('success');
    expect(verdictColor('SKILL_NOT_HELPFUL')).toBe('error');
    expect(verdictColor(null)).toBe('default');
    expect(benchmarkRunStatusColor('completed')).toBe('success');
    expect(benchmarkRunStatusColor('WAITING_GATE')).toBe('warning');
    expect(benchmarkRunStatusColor('weird')).toBe('default');
  });

  it('shortId / artifact labels', () => {
    expect(shortId('0123456789abcdef')).toBe('01234567');
    expect(shortId(null)).toBe('—');
    expect(formatWithoutArtifactShort('SKILL', t)).toBe('benchmark.woSkill');
    expect(formatNoArtifactLabel('SKILL', t)).toBe('benchmark.noSkill');
    expect(formatNoArtifactLabel('OTHER', t)).toBe('benchmark.noArtifact');
  });

  it('isCommentForRun matches run or benchmark id, empty = all', () => {
    expect(isCommentForRun(null, 'r1', 'b1')).toBe(true);
    expect(isCommentForRun('R1', 'r1', 'b1')).toBe(true);
    expect(isCommentForRun('B1', 'r1', 'b1')).toBe(true);
    expect(isCommentForRun('x', 'r1', 'b1')).toBe(false);
  });

  it('normalizeLineComments filters invalid, parse/serialize round-trip', () => {
    const raw = [
      { path: 'a.txt', side: 'A', line: 3, text: 'hi', benchmark_run_id: 'B' },
      { path: '', side: 'A', line: 1, text: 'bad' }, // dropped (no path)
      { path: 'b.txt', side: 'X', line: 1, text: 'bad' }, // dropped (bad side)
    ];
    const norm = normalizeLineComments(raw);
    expect(norm.length).toBe(1);
    expect(norm[0]?.path).toBe('a.txt');
    expect(parseLineCommentsJson(toLineCommentsJson(raw)).length).toBe(1);
    expect(parseLineCommentsJson('not json')).toEqual([]);
  });

  it('parseMajor / isUuidLike (via resolveReadableVersion)', () => {
    expect(parseMajor('3.5')).toBe(3);
    expect(parseMajor(null)).toBeNull();
    // isUuidLike checked indirectly: UUID-shaped version falls back to canonical.
    expect(
      resolveReadableVersion({
        version: '123e4567-e89b-12d3-a456-426614174000',
        canonical_name: 'foo@4.1',
      }),
    ).toBe('4.1');
    expect(resolveReadableVersion({ version: 'v1.2' })).toBe('v1.2');
  });

  it('resolveReadableVersion prefers non-uuid, falls back to canonical', () => {
    expect(resolveReadableVersion({ version: '2.0' } as LabSkillVersion)).toBe('2.0');
    expect(
      resolveReadableVersion({
        version: '123e4567-e89b-12d3-a456-426614174000',
        canonical_name: 'foo@4.1',
      } as LabSkillVersion),
    ).toBe('4.1');
    expect(resolveReadableVersion(null)).toBe('');
  });

  it('resolveVersionLabelById / resolveEffectiveVersionId', () => {
    const versions: LabSkillVersion[] = [
      { version_id: 'v1', version: '1.0' } as LabSkillVersion,
      { version_id: 'v2', version: '2.0' } as LabSkillVersion,
    ];
    expect(resolveVersionLabelById(versions, 'v2')).toBe('2.0');
    expect(resolveVersionLabelById(versions, 'missing')).toBeNull();
    expect(resolveEffectiveVersionId('v2', versions)).toBe('v2');
    expect(resolveEffectiveVersionId('missing', versions)).toBe('v1');
    expect(resolveEffectiveVersionId(null, [])).toBeNull();
  });

  it('detectLanguage', () => {
    expect(detectLanguage('a/b/File.java')).toBe('java');
    expect(detectLanguage('readme.md')).toBe('markdown');
    expect(detectLanguage('x.unknown')).toBe('plaintext');
    expect(detectLanguage(null)).toBe('plaintext');
  });

  it('toTreeData builds nested tree', () => {
    const tree = toTreeData([
      { path: 'src/app/main.js' },
      { path: 'src/util.js' },
    ] as LabResultFile[]);
    const src = tree.find((n) => n.title === 'src');
    expect(src).toBeTruthy();
    expect(src?.isLeaf).toBe(false);
    expect(src?.children?.find((c) => c.title === 'app')).toBeTruthy();
  });

  it('formatBytes', () => {
    expect(formatBytes(0)).toBe('0 B');
    expect(formatBytes(512)).toBe('512 B');
    expect(formatBytes(2048)).toBe('2.0 KB');
  });

  it('isFileDifferent', () => {
    expect(isFileDifferent({ exists_a: true, exists_b: false } as LabResultFile)).toBe(true);
    expect(isFileDifferent({ exists_a: false, exists_b: false } as LabResultFile)).toBe(false);
    expect(
      isFileDifferent({
        exists_a: true,
        exists_b: true,
        content_a: 'x',
        content_b: 'y',
      } as LabResultFile),
    ).toBe(true);
    expect(
      isFileDifferent({
        exists_a: true,
        exists_b: true,
        content_a: 'x',
        content_b: 'x',
      } as LabResultFile),
    ).toBe(false);
  });
});
