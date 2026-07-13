import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';

const css = readFileSync(new URL('../src/styles.css', import.meta.url), 'utf8');

function cssRule(selector) {
  const escapedSelector = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const match = css.match(new RegExp(`${escapedSelector}\\s*\\{([^}]*)\\}`));
  return match?.[1] || '';
}

describe('RunLaunch styles', () => {
  it('keeps flow alias status text the same size as repository values', () => {
    const repositoryValueRule = cssRule('.run-launch-repository-value');
    const statusRule = cssRule('.run-launch-flow-alias-status');

    assert.match(repositoryValueRule, /font-size:\s*11px/);
    assert.match(repositoryValueRule, /line-height:\s*1\.2/);
    assert.equal(statusRule.includes('font-size:'), false);
    assert.equal(statusRule.includes('line-height:'), false);
  });
});

describe('Schedule styles', () => {
  it('keeps the Flow selector at half-row width next to project artifact repository', () => {
    const flowRowRule = cssRule('.schedule-flow-select-row');

    assert.match(flowRowRule, /grid-template-columns:\s*minmax\(0,\s*1fr\)\s+minmax\(0,\s*1fr\)/);
  });
});
