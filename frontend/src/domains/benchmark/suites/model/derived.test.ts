import { describe, expect, it } from 'vitest';
import type { CellDto, JudgeOutRecord } from './types';
import {
  autoKey,
  fmtDelta,
  fmtMs,
  fmtScore,
  fmtTok,
  lossSummary,
  needsHuman,
  scoreBadgeClass,
  scoreColor,
  slug,
  taskWinnerKeys,
  workSquareState,
} from './derived';

const recs: JudgeOutRecord[] = [
  { key: 'Соответствие ТЗ', score: 4 },
  { key: 'Безопасность', score: 2 },
  { key: 'Стиль', score: null, reason: 'no_etalon' },
];

function doneCell(id: string, variantKey: string, records: JudgeOutRecord[], agg: number | null): CellDto {
  return {
    id, taskId: 't1', variantKey, attempt: 1, status: 'done',
    errorCode: null, note: null, runId: null, judgeOut: records,
    needsHuman: false, agg, nUnknown: 0, metrics: null,
    judge: { flow: 'j@1', runId: null, cacheHit: false, failed: false, tokens: null },
  };
}

describe('needsHuman', () => {
  it('needsHuman — some по записям', () => {
    expect(needsHuman(recs)).toBe(false);
    expect(needsHuman([...recs, { key: 'x', score: 5, needsHuman: true }])).toBe(true);
  });
});

describe('лестница score', () => {
  it('пороги ≥4.8/≥4/≥3/ниже и null', () => {
    expect(scoreColor(4.8)).toBe('#389e0d');
    expect(scoreColor(4.79)).toBe('#0958d9');
    expect(scoreColor(4)).toBe('#0958d9');
    expect(scoreColor(3.99)).toBe('#d46b08');
    expect(scoreColor(3)).toBe('#d46b08');
    expect(scoreColor(2.9)).toBe('#cf1322');
    expect(scoreColor(null)).toBe('var(--text-3)');
    expect(scoreBadgeClass(5)).toBe('s6');
    expect(scoreBadgeClass(4.8)).toBe('s6');
    expect(scoreBadgeClass(4)).toBe('s5');
    expect(scoreBadgeClass(3)).toBe('s34');
    expect(scoreBadgeClass(0)).toBe('s12');
    expect(scoreBadgeClass(null)).toBe('unk');
  });
});

describe('форматтеры', () => {
  it('fmtScore/fmtTok/fmtMs', () => {
    expect(fmtScore(null)).toBe('—');
    expect(fmtScore(4)).toBe('4');
    expect(fmtScore(4.25)).toBe('4.3');
    expect(fmtTok(999)).toBe('999');
    expect(fmtTok(1234)).toBe('1.23k');
    expect(fmtTok(1_250_000)).toBe('1.25m');
    expect(fmtTok(2_500_000_000)).toBe('2.50b');
    expect(fmtMs(45000)).toBe('00:00:45');
    expect(fmtMs(59999)).toBe('00:01:00');
    expect(fmtMs(150000)).toBe('00:02:30');
    expect(fmtMs(3_723_000)).toBe('01:02:03');
  });
});

describe('slug / autoKey', () => {
  it('slug и autoKey (fallback v{i+1})', () => {
    expect(slug('Соответствие ТЗ')).toBe('соответствие-тз');
    expect(slug('claude / TDD')).toBe('claude-tdd');
    expect(autoKey('claude / TDD', 1)).toBe('claude-tdd');
    expect(autoKey('  ', 2)).toBe('v3');
  });
});

describe('workSquareState', () => {
  it('статус клетки → состояние квадрата hero-WorkBar; нет клетки = pending', () => {
    expect(workSquareState('done')).toBe('done');
    expect(workSquareState('running')).toBe('run');
    expect(workSquareState('evaluating')).toBe('run');
    expect(workSquareState('failed')).toBe('failed');
    expect(workSquareState('skipped')).toBe('skipped');
    expect(workSquareState('pending')).toBe('pending');
    expect(workSquareState(undefined)).toBe('pending');
  });
});

describe('fmtDelta', () => {
  it('округление 0.1, минус U+2212, ноль без знака', () => {
    expect(fmtDelta(-1.6)).toBe('−1.6');
    expect(fmtDelta(-1)).toBe('−1');
    expect(fmtDelta(0)).toBe('0');
    expect(fmtDelta(0.34)).toBe('+0.3');
  });
});

describe('taskWinnerKeys', () => {
  it('максимум agg; равенство → все победители; без agg → null', () => {
    const a = doneCell('c1', 'a', [], 3.4);
    const b = doneCell('c2', 'b', [], 4.1);
    const c = doneCell('c3', 'c', [], 4.1);
    expect(taskWinnerKeys([a, b])).toEqual(['b']);
    expect(taskWinnerKeys([b, c])).toEqual(['b', 'c']);
    expect(taskWinnerKeys([doneCell('c4', 'd', [], null), undefined])).toBeNull();
  });
});

describe('lossSummary', () => {
  it('одноимённые метрики против победителя; сильнейший провал — первым', () => {
    const loser = doneCell('cl', 'b', [
      { key: 'Тесты', score: 2 },
      { key: 'Стиль', score: 4 },
      { key: 'Только у проигравшего', score: 5 },
      { key: 'Без данных', score: null, reason: 'no_etalon' },
    ], 3);
    const winner = doneCell('cw', 'a', [
      { key: 'Тесты', score: 4.5 },
      { key: 'Стиль', score: 4 },
      { key: 'Только у победителя', score: 5 },
    ], 4.5);
    expect(lossSummary(loser, winner)).toEqual([
      { key: 'Тесты', loserScore: 2, winnerScore: 4.5, diff: -2.5 },
      { key: 'Стиль', loserScore: 4, winnerScore: 4, diff: 0 },
    ]);
    expect(lossSummary(winner, loser)[0]!.key).toBe('Стиль');
  });
});
