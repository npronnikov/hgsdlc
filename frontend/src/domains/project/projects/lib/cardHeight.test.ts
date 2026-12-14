import { describe, expect, it, vi } from 'vitest';
import { CARD_LAYOUT, CARD_TEXT_STYLES, estimateCardHeight } from './cardHeight';

/** Подсчёт строк по числу символов: по 20 на строку для любого непустого текста. */
const lines = vi.fn((text: string | null | undefined, _style: unknown, width: number) =>
    Math.ceil(String(text ?? '').length / Math.floor(width / 8)) || 0);

describe('estimateCardHeight', () => {
  it('adds up the frame, the header, the repository panel and the footer', () => {
    const frame = 2 * CARD_LAYOUT.cardBorder + 2 * CARD_LAYOUT.bodyPadding;
    expect(estimateCardHeight({ name: 'Billing', repositoryRows: 0 }, 431, lines)).toBe(frame + 32 + 76 + 18 + 2 * CARD_LAYOUT.blockGap);
    expect(estimateCardHeight({ name: 'Billing', repositoryRows: 1 }, 431, lines))
      .toBe(frame + 32 + CARD_LAYOUT.repositoryPanelBase + 18 + 2 * CARD_LAYOUT.blockGap);
    expect(estimateCardHeight({ name: 'Billing', repositoryRows: 3 }, 431, lines))
      .toBe(frame + 32 + (CARD_LAYOUT.repositoryPanelBase + 2 * CARD_LAYOUT.repositoryRow) + 18 + 2 * CARD_LAYOUT.blockGap);
  });

  it('grows with the description and the wrapped name and skips a blank description', () => {
    const plain = estimateCardHeight({ name: 'Billing', repositoryRows: 1 }, 431, lines);
    expect(estimateCardHeight({ name: 'Billing', description: '   ', repositoryRows: 1 }, 431, lines)).toBe(plain);
    expect(estimateCardHeight({ name: 'Billing', description: 'Коротко', repositoryRows: 1 }, 431, lines))
      .toBeCloseTo(plain + CARD_LAYOUT.descriptionMinHeight + CARD_LAYOUT.blockGap, 5);
    // Описание из 60 символов занимает две строки (по 50 символов в строку); название из 40 символов — тоже две
    expect(estimateCardHeight({ name: 'Billing', description: 'x'.repeat(60), repositoryRows: 1 }, 431, lines))
      .toBeCloseTo(plain + 2 * CARD_TEXT_STYLES.description.lineHeight + CARD_LAYOUT.blockGap, 5);
    expect(estimateCardHeight({ name: 'n'.repeat(40), repositoryRows: 1 }, 431, lines))
      .toBeCloseTo(plain - 32 + 2 * CARD_TEXT_STYLES.name.lineHeight, 5);
  });

  it('measures the name in the width left by the actions and the description in the body width', () => {
    estimateCardHeight({ name: 'Billing API', description: 'Описания', repositoryRows: 2 }, 431, lines);
    const [nameText, , nameWidth] = lines.mock.calls.at(-2) as [string, unknown, number];
    const [descriptionText, , descriptionWidth] = lines.mock.calls.at(-1) as [string, unknown, number];
    const body = 431 - 2 * CARD_LAYOUT.cardBorder - 2 * CARD_LAYOUT.bodyPadding;
    expect(nameText).toBe('Billing API');
    expect(nameWidth).toBe(body - CARD_LAYOUT.headerActionsGap - CARD_LAYOUT.headerMenuButton - CARD_LAYOUT.headerStatusTag);
    expect(descriptionText).toBe('Описания');
    expect(descriptionWidth).toBe(body);
  });
});
