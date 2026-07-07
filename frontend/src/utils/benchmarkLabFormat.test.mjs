import test from 'node:test';
import assert from 'node:assert/strict';
import {
  formatBenchmarkVerdictLabel,
  verdictColor,
  benchmarkRunStatusColor,
  shortId,
  formatWithoutArtifactShort,
  formatNoArtifactLabel,
  isCommentForRun,
  normalizeLineComments,
  parseLineCommentsJson,
  toLineCommentsJson,
  parseMajor,
  isUuidLike,
  resolveReadableVersion,
  resolveVersionLabelById,
  resolveEffectiveVersionId,
  detectLanguage,
  toTreeData,
  formatBytes,
  isFileDifferent,
} from './benchmarkLabFormat.js';

test('benchmarkLabFormat helpers', async (t) => {
  await t.test('formatBenchmarkVerdictLabel with/without artifact B', () => {
    assert.equal(formatBenchmarkVerdictLabel('SKILL_USEFUL', { artifact_id_b: 'b', artifact_id: 'A1' }), 'Run A better (A1)');
    assert.equal(formatBenchmarkVerdictLabel('SKILL_USEFUL', {}), 'Skill useful');
    assert.equal(formatBenchmarkVerdictLabel('NEUTRAL', {}), 'Neutral / Skip');
    assert.equal(formatBenchmarkVerdictLabel(null, {}), '—');
  });

  await t.test('verdictColor / benchmarkRunStatusColor', () => {
    assert.equal(verdictColor('SKILL_USEFUL'), 'success');
    assert.equal(verdictColor('SKILL_NOT_HELPFUL'), 'error');
    assert.equal(verdictColor(null), 'default');
    assert.equal(benchmarkRunStatusColor('completed'), 'success');
    assert.equal(benchmarkRunStatusColor('WAITING_GATE'), 'warning');
    assert.equal(benchmarkRunStatusColor('weird'), 'default');
  });

  await t.test('shortId / artifact labels', () => {
    assert.equal(shortId('0123456789abcdef'), '01234567');
    assert.equal(shortId(null), '—');
    assert.equal(formatWithoutArtifactShort('SKILL'), 'w/o skill');
    assert.equal(formatNoArtifactLabel('SKILL'), 'no skill');
    assert.equal(formatNoArtifactLabel('OTHER'), 'no artifact');
  });

  await t.test('isCommentForRun matches run or benchmark id, empty = all', () => {
    assert.equal(isCommentForRun(null, 'r1', 'b1'), true);
    assert.equal(isCommentForRun('R1', 'r1', 'b1'), true);
    assert.equal(isCommentForRun('B1', 'r1', 'b1'), true);
    assert.equal(isCommentForRun('x', 'r1', 'b1'), false);
  });

  await t.test('normalizeLineComments filters invalid, parse/serialize round-trip', () => {
    const raw = [
      { path: 'a.txt', side: 'A', line: 3, text: 'hi', benchmark_run_id: 'B' },
      { path: '', side: 'A', line: 1, text: 'bad' }, // dropped (no path)
      { path: 'b.txt', side: 'X', line: 1, text: 'bad' }, // dropped (bad side)
    ];
    const norm = normalizeLineComments(raw);
    assert.equal(norm.length, 1);
    assert.equal(norm[0].path, 'a.txt');
    assert.deepEqual(parseLineCommentsJson(toLineCommentsJson(raw)).length, 1);
    assert.deepEqual(parseLineCommentsJson('not json'), []);
  });

  await t.test('parseMajor / isUuidLike', () => {
    assert.equal(parseMajor('3.5'), 3);
    assert.equal(parseMajor(null), null);
    assert.equal(isUuidLike('123e4567-e89b-12d3-a456-426614174000'), true);
    assert.equal(isUuidLike('v1.2'), false);
  });

  await t.test('resolveReadableVersion prefers non-uuid, falls back to canonical', () => {
    assert.equal(resolveReadableVersion({ version: '2.0' }), '2.0');
    assert.equal(resolveReadableVersion({ version: '123e4567-e89b-12d3-a456-426614174000', canonical_name: 'foo@4.1' }), '4.1');
    assert.equal(resolveReadableVersion(null), '');
  });

  await t.test('resolveVersionLabelById / resolveEffectiveVersionId', () => {
    const versions = [{ version_id: 'v1', version: '1.0' }, { version_id: 'v2', version: '2.0' }];
    assert.equal(resolveVersionLabelById(versions, 'v2'), '2.0');
    assert.equal(resolveVersionLabelById(versions, 'missing'), null);
    assert.equal(resolveEffectiveVersionId('v2', versions), 'v2');
    assert.equal(resolveEffectiveVersionId('missing', versions), 'v1');
    assert.equal(resolveEffectiveVersionId(null, []), null);
  });

  await t.test('detectLanguage', () => {
    assert.equal(detectLanguage('a/b/File.java'), 'java');
    assert.equal(detectLanguage('readme.md'), 'markdown');
    assert.equal(detectLanguage('x.unknown'), 'plaintext');
    assert.equal(detectLanguage(null), 'plaintext');
  });

  await t.test('toTreeData builds nested tree', () => {
    const tree = toTreeData([{ path: 'src/app/main.js' }, { path: 'src/util.js' }]);
    const src = tree.find((n) => n.title === 'src');
    assert.ok(src);
    assert.equal(src.isLeaf, false);
    assert.ok(src.children.find((c) => c.title === 'app'));
  });

  await t.test('formatBytes', () => {
    assert.equal(formatBytes(0), '0 B');
    assert.equal(formatBytes(512), '512 B');
    assert.equal(formatBytes(2048), '2.0 KB');
  });

  await t.test('isFileDifferent', () => {
    assert.equal(isFileDifferent({ exists_a: true, exists_b: false }), true);
    assert.equal(isFileDifferent({ exists_a: false, exists_b: false }), false);
    assert.equal(isFileDifferent({ exists_a: true, exists_b: true, content_a: 'x', content_b: 'y' }), true);
    assert.equal(isFileDifferent({ exists_a: true, exists_b: true, content_a: 'x', content_b: 'x' }), false);
  });
});
