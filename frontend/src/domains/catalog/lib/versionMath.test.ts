import { describe, it, expect } from 'vitest';

import {
  DEFAULT_VERSION,
  compareVersions,
  nextMajorVersion,
  nextMinorVersion,
  parseMajorMinor,
} from './versionMath';

describe('parseMajorMinor', () => {
  it('valid major.minor', () => {
    expect(parseMajorMinor('1.2')).toEqual({ major: 1, minor: 2, valid: true });
  });

  it('valid major.minor.patch (patch discarded)', () => {
    expect(parseMajorMinor('3.5.7')).toEqual({ major: 3, minor: 5, valid: true });
  });

  it('invalid versions -> {0,0,valid:false}', () => {
    expect(parseMajorMinor('abc')).toEqual({ major: 0, minor: 0, valid: false });
    expect(parseMajorMinor('1')).toEqual({ major: 0, minor: 0, valid: false });
    expect(parseMajorMinor('1.2.3.4')).toEqual({ major: 0, minor: 0, valid: false });
    expect(parseMajorMinor('1.2-beta')).toEqual({ major: 0, minor: 0, valid: false });
  });

  it('empty / null / undefined -> fallback to DEFAULT_VERSION (0.1)', () => {
    expect(parseMajorMinor('')).toEqual({ major: 0, minor: 1, valid: true });
    expect(parseMajorMinor('   ')).toEqual({ major: 0, minor: 1, valid: true });
    expect(parseMajorMinor(null)).toEqual({ major: 0, minor: 1, valid: true });
    expect(parseMajorMinor(undefined)).toEqual({ major: 0, minor: 1, valid: true });
  });
});

describe('compareVersions', () => {
  it('major then minor', () => {
    expect(compareVersions({ major: 1, minor: 0 }, { major: 0, minor: 9 })).toBeGreaterThan(0);
    expect(compareVersions({ major: 1, minor: 1 }, { major: 1, minor: 1 })).toBe(0);
    expect(compareVersions({ major: 0, minor: 5 }, { major: 1, minor: 0 })).toBeLessThan(0);
    expect(compareVersions({ major: 2, minor: 0 }, { major: 1, minor: 9 })).toBeGreaterThan(0);
  });
});

describe('nextMajorVersion / nextMinorVersion', () => {
  it('increments', () => {
    expect(nextMajorVersion('1.2')).toBe('2.0');
    expect(nextMinorVersion('1.2')).toBe('1.3');
    expect(nextMinorVersion('0.1')).toBe('0.2');
  });

  it('invalid -> defaults', () => {
    expect(nextMajorVersion('bad')).toBe('1.0');
    expect(nextMinorVersion('bad')).toBe(DEFAULT_VERSION);
  });
});
