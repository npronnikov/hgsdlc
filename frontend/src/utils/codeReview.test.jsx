import { describe, it, expect } from 'vitest';
import { matchesAnyEditablePath, matchesEditablePath } from './codeReview.js';

describe('matchesAnyEditablePath — .hgsdlc staged copies are never editable', () => {
  it('исключает .hgsdlc-staged-копию, даже если она суффикс-совпадает с editable-путём', () => {
    // Реальный editable-артефакт объявлен как input/questionnaire.json; его run-scoped
    // staged-копия под .hgsdlc/nodes/.../attempt-N/ НЕ должна считаться editable (submit
    // пишет реальный файл workspace, staged-копия — лишь отображательный дубль).
    const staged = '.hgsdlc/nodes/human-input-review/attempt-1/input/questionnaire.json';
    expect(matchesAnyEditablePath(staged, ['input/questionnaire.json'])).toBe(false);
  });

  it('реальный файл в корне остаётся editable', () => {
    expect(matchesAnyEditablePath('input/questionnaire.json', ['input/questionnaire.json'])).toBe(true);
  });

  it('реальный файл остаётся editable, даже если объявленный editable-путь указывает под .hgsdlc', () => {
    const declaredUnderHgsdlc = '.hgsdlc/nodes/human-input-review/attempt-1/input/questionnaire.json';
    expect(matchesAnyEditablePath('input/questionnaire.json', [declaredUnderHgsdlc])).toBe(true);
  });

  it('точечный корневой .hgsdlc тоже исключается', () => {
    expect(matchesAnyEditablePath('.hgsdlc/x.json', ['.hgsdlc/x.json'])).toBe(false);
  });

  it('точное совпадение текущего editable-артефакта под .hgsdlc допускается', () => {
    const currentEditable = '.hgsdlc/nodes/human-answer-questions/attempt-1/questions.md';
    expect(matchesAnyEditablePath(currentEditable, [currentEditable])).toBe(true);
  });

  it('обычные пути без .hgsdlc не затронуты (regression)', () => {
    // суффикс-матч для монорепо-префикса продолжает работать
    expect(matchesEditablePath('repo/pkg/src/App.java', 'src/App.java')).toBe(true);
    expect(matchesAnyEditablePath('repo/pkg/src/App.java', ['src/App.java'])).toBe(true);
  });
});
