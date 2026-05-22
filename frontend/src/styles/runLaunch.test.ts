import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

// vitest запускается из корня frontend/, поэтому styles.css лежит рядом с cwd.
const cssPath = resolve(process.cwd(), 'src/styles/styles.css');
const css = readFileSync(cssPath, 'utf8');

function cssRule(selector: string): string {
  const escapedSelector = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const match = css.match(new RegExp(`${escapedSelector}\\s*\\{([^}]*)\\}`));
  return match?.[1] || '';
}

describe('RunLaunch styles', () => {
  it('keeps flow alias status text the same size as repository values', () => {
    const repositoryValueRule = cssRule('.run-launch-repository-value');
    const statusRule = cssRule('.run-launch-flow-alias-status');

    expect(repositoryValueRule).toMatch(/font-size:\s*11px/);
    expect(repositoryValueRule).toMatch(/line-height:\s*1\.2/);
    expect(statusRule.includes('font-size:')).toBe(false);
    expect(statusRule.includes('line-height:')).toBe(false);
  });

  it('renders request text and attachments as one bordered composer', () => {
    const composerRule = cssRule('.run-launch-request-composer');
    const trayRule = cssRule('.run-launch-request-composer-tray');

    expect(composerRule).toMatch(/border:\s*1px solid var\(--border\)/);
    expect(composerRule).toMatch(/overflow:\s*hidden/);
    expect(composerRule).toMatch(/background:\s*var\(--surface\)/);
    expect(trayRule).toMatch(/border-top:\s*1px solid var\(--border\)/);
    expect(trayRule).toMatch(/flex-wrap:\s*wrap/);
    expect(css).toMatch(
      /\.run-launch-request-composer \.ant-input:focus\s*\{[^}]*background:\s*var\(--surface\) !important/s,
    );
    expect(css).not.toContain('.run-launch-request-composer-hint');
  });

  it('reflows attachment chips at narrow widths', () => {
    expect(css).toContain('@media (max-width: 560px)');
    expect(css).toContain('.run-launch-request-composer-tray');
    expect(css).toContain('.run-launch-request-composer-summary');
    expect(css).toContain('.run-launch-request-file-name');
    expect(css).toMatch(
      /@media \(max-width: 560px\)[\s\S]*\.run-launch-request-composer-tray > \.ant-upload-wrapper\s*\{[^}]*display:\s*contents/,
    );
    expect(css).toMatch(
      /@media \(max-width: 560px\)[\s\S]*\.run-launch-request-composer-summary\s*\{[^}]*order:\s*2/,
    );
    expect(css).toMatch(
      /@media \(max-width: 560px\)[\s\S]*\.run-launch-request-composer-tray \.ant-upload-list\s*\{[^}]*order:\s*3/,
    );
  });
});

describe('Schedule styles', () => {
  it('keeps the Flow selector at half-row width next to project artifact repository', () => {
    const flowRowRule = cssRule('.schedule-flow-select-row');

    expect(flowRowRule).toMatch(
      /grid-template-columns:\s*minmax\(0,\s*1fr\)\s+minmax\(0,\s*1fr\)/,
    );
  });
});

describe('Flow editor connection hints', () => {
  it('pulses handles on available connection target nodes', () => {
    const connectionHandleRule = cssRule('.flow-node .react-flow__handle.flow-node-handle-connection-candidate');

    expect(connectionHandleRule).toMatch(/animation:\s*flowConnectionHandlePulse\s+0\.95s\s+ease-in-out\s+infinite/);
    expect(connectionHandleRule).toMatch(/z-index:\s*4/);
    expect(css).toContain('@keyframes flowConnectionHandlePulse');
  });

  it('disables connection hint animations when reduced motion is requested', () => {
    const reducedMotionStart = css.indexOf('@media (prefers-reduced-motion: reduce)');
    const reducedMotionEnd = css.indexOf('\n.brand-collapsed', reducedMotionStart);
    const reducedMotionRule = css.slice(reducedMotionStart, reducedMotionEnd);

    expect(reducedMotionRule).toContain('.flow-node.is-connection-target-available');
    expect(reducedMotionRule).toContain('.flow-node-handle-connection-candidate');
    expect(reducedMotionRule).toContain('.is-existing-connection-highlighted .react-flow__edge-path');
    expect(reducedMotionRule).toMatch(/animation:\s*none\s*!important/);
  });
});
