// Применение line-delta предложения ассистента к тексту YAML флоу.
// Семантика — как в скилле proposals.md: строки 1-based; диапазон
// [startLine..endLine] включительно заменяется на content; endLine опущен →
// чистая вставка перед startLine; content="" → удаление диапазона.
// baseLineCount — число строк базы, по которому агент считал координаты:
// не совпало с фактическим текстом → отказ (драфт изменился, применение
// вслепую исказило бы чужие строки).

import type { FlowEditDelta } from '@domains/assistant';

export type FlowDeltaResult = { ok: true; text: string } | { ok: false; reason: 'stale-base' | 'bad-range' };

export function applyFlowDelta(yaml: string, delta: FlowEditDelta): FlowDeltaResult {
  // baseLineCount counts VISIBLE lines: a single terminating newline is not a line
  // ('a\nb\n' has 2); CRLF is normalized so a hand-edited base counts the same.
  const text = yaml.replace(/\r\n/g, '\n').replace(/\n$/, '');
  const lines = text.split('\n');
  if (lines.length !== delta.baseLineCount) {
    return { ok: false, reason: 'stale-base' };
  }
  const { startLine, endLine = startLine - 1, content } = delta;
  if (!Number.isInteger(startLine) || startLine < 1 || startLine > lines.length + 1) {
    return { ok: false, reason: 'bad-range' };
  }
  if (!Number.isInteger(endLine) || endLine < startLine - 1 || endLine > lines.length) {
    return { ok: false, reason: 'bad-range' };
  }
  const contentLines = content === ''
    ? []
    : (content.endsWith('\n') ? content.slice(0, -1) : content).split('\n');
  const next = [...lines.slice(0, startLine - 1), ...contentLines, ...lines.slice(endLine)];
  return { ok: true, text: next.join('\n') };
}
