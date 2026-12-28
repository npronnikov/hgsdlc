/**
 * Подсчёт числа строк текста заданной ширины без обращения к раскладке: ширина измеряется
 * на холсте тем же шрифтом, что и в стилях. Нужен, чтобы заранее узнать высоту карточек,
 * которые ещё не отрисованы (виртуальная сетка), — раскладка для этого слишком дорога.
 *
 * Переносы считаются по пробелам, а также после дефиса и слэша, за которыми идёт буква.
 * Правила браузера немного богаче (адреса, цифры после дефиса), поэтому в редких случаях
 * оценка даёт на строку больше; отрисованный ряд уточняется настоящей высотой.
 */

export interface TextStyle {
    /** Строка font из computed style, например `600 18px Inter, "Segoe UI", sans-serif`. */
    font: string;
    letterSpacing: number;
    lineHeight: number;
}

/** Измеритель ширины: заменяется в тестах, где холста нет. */
export type TextWidthMeasurer = (text: string, style: TextStyle) => number;

export interface LineCounter {
    /** 0 для пустого или одних пробелов. */
    lines(text: string | null | undefined, style: TextStyle, width: number): number;
    /** Сбросить кэш: изменился шрифт или тема. */
    clear(): void;
}

/** Точки возможного переноса: после пробела; после дефиса или слэша, за которым идёт буква. */
export function splitBreakSegments(text: string): string[] {
    const segments: string[] = [];
    let start = 0;
    for (let i = 0; i < text.length; i += 1) {
        const char = text[i];
        const next = text[i + 1];
        const breaks =
            char === ' ' ||
            ((char === '-' || char === '/') && next !== undefined && /[A-Za-zА-Яа-яЁё]/.test(next));
        if (breaks && next !== undefined) {
            segments.push(text.slice(start, i + 1));
            start = i + 1;
        }
    }
    if (start < text.length) {
        segments.push(text.slice(start));
    }
    return segments;
}

/** Жадный перенос: слово переносится, когда вместе с текущей строкой оно не влезает. */
export function countLines(text: string | null | undefined, style: TextStyle, width: number, measure: TextWidthMeasurer): number {
    const value = String(text ?? '').replace(/\s+/g, ' ').trim();
    if (!value) {
        return 0;
    }
    let lines = 1;
    let current = '';
    for (const segment of splitBreakSegments(value)) {
        const candidate = current + segment;
        if (current.trim() !== '' && measure(candidate, style) > width) {
            lines += 1;
            current = segment.replace(/^ /, '');
        } else {
            current = candidate;
        }
    }
    return lines;
}

function canvasMeasurer(): TextWidthMeasurer | null {
    if (typeof document === 'undefined') {
        return null;
    }
    const context = document.createElement('canvas').getContext('2d');
    if (!context) {
        return null;
    }
    let lastStyle: TextStyle | null = null;
    return (text, style) => {
        if (lastStyle !== style) {
            context.font = style.font;
            context.letterSpacing = `${style.letterSpacing}px`;
            lastStyle = style;
        }
        return context.measureText(text).width;
    };
}

/** Запасной измеритель для среды без холста: средняя ширина символа 0.55 от размера шрифта. */
function approximateMeasurer(): TextWidthMeasurer {
    return (text, style) => {
        const size = Number(/(\d+(?:\.\d+)?)px/.exec(style.font)?.[1] ?? 16);
        return [...text].length * size * 0.55 + style.letterSpacing * text.length;
    };
}

export function createLineCounter(measure: TextWidthMeasurer | null = canvasMeasurer()): LineCounter {
    const measurer = measure ?? approximateMeasurer();
    const cache = new Map<string, number>();
    return {
        lines(text, style, width) {
            const key = `${style.font}\u0000${style.letterSpacing}\u0000${Math.round(width * 64)}\u0000${String(text ?? '')}`;
            const cached = cache.get(key);
            if (cached !== undefined) {
                return cached;
            }
            const counted = countLines(text, style, width, measurer);
            if (cache.size > 50000) {
                cache.clear();
            }
            cache.set(key, counted);
            return counted;
        },
        clear() {
            cache.clear();
        },
    };
}
