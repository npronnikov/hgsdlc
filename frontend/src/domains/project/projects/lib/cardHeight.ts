/**
 * Оценка высоты карточки проекта по её содержимому — чтобы виртуальная сетка знала высоту
 * ряда до того, как карточка отрисована. Отрисованный ряд уточняется настоящей высотой.
 *
 * Геометрия повторяет styles.css (.resource-card*, .project-repository*): карточка — колонка
 * блоков с отступом 14px между ними. Изменившиеся там отступы или высоты нужно поправить и здесь.
 */

import { useCallback, useRef, useState } from 'react';
import { createLineCounter, type LineCounter, type TextStyle } from './textLines';

export const CARD_LAYOUT = {
    cardBorder: 1,
    bodyPadding: 14,
    blockGap: 14,
    /** Кнопка меню в шапке задаёт минимальную высоту, название переносится строками по 29px. */
    headerMinHeight: 32,
    descriptionMinHeight: 38,
    /** Панель репозиториев без строк: рамка, поля, заголовок, шапка таблицы. */
    repositoryPanelBase: 104,
    repositoryRow: 33,
    footerHeight: 18,
    /** Ширина, недоступная для названия: отступ до кнопок, кнопка меню и статус. */
    headerActionsGap: 12,
    headerMenuButton: 32,
    headerStatusTag: 64,
} as const;

/** Шрифты названия и описания — те же, что в styles.css. */
export const CARD_TEXT_STYLES = {
    name: { font: '600 18px Inter, "Segoe UI", sans-serif', letterSpacing: 0.2, lineHeight: 29.08 },
    description: { font: '13px Inter, "Segoe UI", sans-serif', letterSpacing: -0.0675, lineHeight: 19.5 },
} as const satisfies Record<string, TextStyle>;

export interface CardContent {
    name?: string | null;
    description?: string | null;
    /** Сколько репозиториев показано на карточке. */
    repositoryRows: number;
}

export function estimateCardHeight(
    card: CardContent,
    columnWidth: number,
    lines: (text: string | null | undefined, style: TextStyle, width: number) => number,
): number {
    const innerWidth = Math.max(0, columnWidth - 2 * CARD_LAYOUT.cardBorder - 2 * CARD_LAYOUT.bodyPadding);
    const blocks: number[] = [];
    const nameWidth = Math.max(
        0,
        innerWidth - CARD_LAYOUT.headerActionsGap - CARD_LAYOUT.headerMenuButton - CARD_LAYOUT.headerStatusTag,
    );
    blocks.push(
        Math.max(
            CARD_LAYOUT.headerMinHeight,
            lines(card.name, CARD_TEXT_STYLES.name, nameWidth) * CARD_TEXT_STYLES.name.lineHeight,
        ),
    );
    if (card.description?.trim()) {
        blocks.push(
            Math.max(
                CARD_LAYOUT.descriptionMinHeight,
                lines(card.description, CARD_TEXT_STYLES.description, innerWidth)
                    * CARD_TEXT_STYLES.description.lineHeight,
            ),
        );
    }
    blocks.push(
        card.repositoryRows > 0
            ? CARD_LAYOUT.repositoryPanelBase + CARD_LAYOUT.repositoryRow * (card.repositoryRows - 1)
            : CARD_LAYOUT.repositoryPanelBase - 28,
    );
    blocks.push(CARD_LAYOUT.footerHeight);
    const content = blocks.reduce((sum, height) => sum + height, 0);
    return content + CARD_LAYOUT.blockGap * (blocks.length - 1)
        + 2 * CARD_LAYOUT.cardBorder + 2 * CARD_LAYOUT.bodyPadding;
}

export interface CardHeightEstimator {
    estimate: (card: CardContent, columnWidth: number) => number;
    /** Увеличить, когда оценки нужно пересчитать (загрузился шрифт). */
    version: number;
    invalidate: () => void;
}

export function useCardHeightEstimator(): CardHeightEstimator {
    const counter = useRef<LineCounter | null>(null);
    if (!counter.current) {
        counter.current = createLineCounter();
    }
    const [version, setVersion] = useState(0);
    const invalidate = useCallback(() => {
        counter.current?.clear();
        setVersion((value) => value + 1);
    }, []);
    const estimate = useCallback(
        (card: CardContent, columnWidth: number) => estimateCardHeight(card, columnWidth, counter.current!.lines),
        [],
    );
    return { estimate, version, invalidate };
}
