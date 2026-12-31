/**
 * useVirtualGrid — виртуальная сетка карточек с рядами разной высоты.
 *
 * В DOM существуют только ряды у видимой области; остальные заменены двумя распорками, поэтому
 * высота прокрутки и положение полосы не отличаются от полного списка, а число узлов DOM зависит
 * от размера окна, а не от списка.
 *
 * Высота ряда заранее неизвестна: карточка ещё не отрисована. Ряд получает оценку — высоту самой
 * высокой своей карточки, посчитанную по содержимому ({@link VirtualGridOptions.estimateItemHeight}).
 * Отрисованные ряды идут своей настоящей высотой, и она запоминается; если она отличается от
 * оценки, раскладка пересчитывается до отрисовки кадра, а прокрутка сдвигается на ту же величину,
 * чтобы видимое содержимое не прыгнуло.
 */

import { useCallback, useLayoutEffect, useRef, useState, type CSSProperties, type RefCallback } from 'react';

export interface VirtualGridOptions<T> {
    /** Ожидаемая высота карточки в колонке шириной columnWidth. */
    estimateItemHeight: (item: T, columnWidth: number) => number;
    keyOf: (item: T) => string;
    gap?: number;
    minColumnWidth?: number;
    /** Ряды сверх видимых, которые держать смонтированными сверху и снизу. */
    overscanRows?: number;
    /** Увеличьте, чтобы пересчитать оценки (например, после загрузки шрифтов). */
    version?: number;
    /** Когда значение меняется (сменился фильтр), список прокручивается к своему началу. */
    resetScrollKey?: unknown;
}

export interface VirtualRow<T> {
    index: number;
    key: string;
    items: T[];
}

export interface VirtualGridView<T> {
    /** Callback-ссылка: пересчёт привязан к моменту появления сетки, а не только к длине списка. */
    outerRef: RefCallback<HTMLDivElement>;
    /** Счётчик изменений раскладки: окно рядов может остаться прежним, а высоты распорок — нет. */
    revision: number;
    rows: VirtualRow<T>[];
    top: number;
    bottom: number;
    columns: number;
    /** Стиль ряда: сетка из колонок; отступ снизу такой же, как между колонками. */
    rowStyle: (row: VirtualRow<T>) => CSSProperties;
}

interface Layout {
    columns: number;
    columnWidth: number;
    heights: number[];
    /** tops[r] — отступ верха ряда r от начала сетки; tops.length = heights.length + 1. */
    tops: number[];
    keys: string[];
    total: number;
}

/** Прокручиваемая область: позиция, размер и подписка на прокрутку. */
interface ScrollArea {
    target: EventTarget;
    scrollTop: number;
    clientHeight: number;
    top: number;
}

/** Ближайший предок с прокруткой; без него прокручивается само окно. */
function findScrollArea(element: HTMLElement): ScrollArea {
    let node = element.parentElement;
    while (node) {
        const overflowY = getComputedStyle(node).overflowY;
        if ((overflowY === 'auto' || overflowY === 'scroll') && node.scrollHeight >= node.clientHeight) {
            const found = node;
            return {
                target: found,
                get scrollTop() { return found.scrollTop; },
                set scrollTop(value: number) { found.scrollTop = value; },
                get clientHeight() { return found.clientHeight; },
                get top() { return found.getBoundingClientRect().top; },
            };
        }
        node = node.parentElement;
    }
    return {
        target: window,
        get scrollTop() { return window.scrollY; },
        set scrollTop(value: number) { window.scrollTo(window.scrollX, value); },
        get clientHeight() { return window.innerHeight; },
        get top() { return 0; },
    };
}

/** Индекс ряда, в котором лежит отступ от начала сетки: последний ряд с tops[r] <= offset. */
function rowAt(tops: number[], offset: number): number {
    let low = 0;
    let high = tops.length - 1;
    while (low < high) {
        const middle = (low + high + 1) >> 1;
        if ((tops[middle] ?? Number.POSITIVE_INFINITY) <= offset) {
            low = middle;
        } else {
            high = middle - 1;
        }
    }
    return low;
}

/** Первый ряд, верх которого не меньше offset; length, если такого нет. */
function firstRowAt(tops: number[], offset: number): number {
    let low = 0;
    let high = tops.length;
    while (low < high) {
        const middle = (low + high) >> 1;
        if ((tops[middle] ?? Number.POSITIVE_INFINITY) < offset) {
            low = middle + 1;
        } else {
            high = middle;
        }
    }
    return low;
}

/** Оценки высоты и ключи рядов: пересчитываются, только когда изменился список, колонки или сами оценки. */
interface RowMetadata<T> {
    items: T[];
    columns: number;
    columnWidth: number;
    version: number;
    estimates: number[];
    keys: string[];
}

export function useVirtualGrid<T>(items: T[], options: VirtualGridOptions<T>): VirtualGridView<T> {
    const { estimateItemHeight, keyOf, gap = 20, minColumnWidth = 380, overscanRows = 3, version = 0, resetScrollKey } = options;
    const [outer, setOuter] = useState<HTMLDivElement | null>(null);
    const outerRef = useCallback((node: HTMLDivElement | null) => setOuter(node), []);
    const [window_, setWindow] = useState({ columns: 1, columnWidth: 0, first: 0, last: 0 });
    // Раскладка меняется и без смены окна (уточнились высоты): распорки должны перерисоваться
    const [revision, setRevision] = useState(0);

    // Оценка и ключ приходят каждой своей версией на рендер: раскладка зависит только от списка,
    // поэтому обращения к ним идут через refs и не перезапускают пересчёт
    const estimateRef = useRef(estimateItemHeight);
    const keyRef = useRef(keyOf);
    const resetRef = useRef<{ key: unknown; seen: boolean }>({ key: resetScrollKey, seen: false });
    const metadataRef = useRef<RowMetadata<T> | null>(null);
    const layoutRef = useRef<Layout>({ columns: 1, columnWidth: 0, heights: [], tops: [0], keys: [], total: 0 });
    const areaRef = useRef<ScrollArea | null>(null);
    const gridTopRef = useRef(0);
    // Замеренная высота ряда по составу его карточек: ключ зависит от колонок, ширины и карточек ряда
    const measuredRef = useRef(new Map<string, number>());
    // Ряд, в котором лежит клавиатурный фокус: он остаётся смонтированным, пока фокус в нём
    const focusedRowRef = useRef<number | null>(null);

    /** Оценки и ключи всех рядов. Дорогое — оценка каждой карточки — выполняется один раз на список. */
    const rowMetadata = useCallback((columns: number, columnWidth: number): RowMetadata<T> => {
        const cached = metadataRef.current;
        if (cached && cached.items === items && cached.columns === columns
            && cached.columnWidth === columnWidth && cached.version === version) {
            return cached;
        }
        const rows = Math.ceil(items.length / columns);
        const estimates = new Array<number>(rows);
        const keys = new Array<string>(rows);
        const prefix = `${columns}x${Math.round(columnWidth)}:`;
        for (let row = 0; row < rows; row += 1) {
            const start = row * columns;
            const end = Math.min(items.length, start + columns);
            let estimate = 0;
            let key = prefix;
            for (let i = start; i < end; i += 1) {
                const item = items[i];
                if (item === undefined) {
                    continue;
                }
                estimate = Math.max(estimate, estimateRef.current(item, columnWidth));
                key += `${keyRef.current(item)},`;
            }
            estimates[row] = estimate;
            keys[row] = key;
        }
        const metadata = { items, columns, columnWidth, version, estimates, keys };
        metadataRef.current = metadata;
        return metadata;
    }, [items, version]);

    /** Высоты и отступы рядов из оценок и уже сделанных замеров: только арифметика, без оценки карточек. */
    const buildLayout = useCallback((columns: number, columnWidth: number): Layout => {
        const { estimates, keys } = rowMetadata(columns, columnWidth);
        const rows = estimates.length;
        const heights = new Array<number>(rows);
        const tops = new Array<number>(rows + 1);
        const measured = measuredRef.current;
        let top = 0;
        for (let row = 0; row < rows; row += 1) {
            tops[row] = top;
            const key = keys[row] ?? '';
            const height = measured.get(key) ?? estimates[row] ?? 0;
            heights[row] = height;
            top += height + gap;
        }
        tops[rows] = Math.max(0, top - gap);
        return { columns, columnWidth, heights, tops, keys, total: tops[rows] };
    }, [rowMetadata, gap]);

    /** Пересчитать видимое окно по текущей прокрутке. */
    const update = useCallback(() => {
        const layout = layoutRef.current;
        const area = areaRef.current;
        const rows = layout.heights.length;
        if (!area || rows === 0) {
            setWindow((prev) => (prev.first === 0 && prev.last === 0 ? prev : { ...prev, first: 0, last: 0 }));
            return;
        }
        const gridTop = gridTopRef.current;
        // Список укоротился, а прокрутка осталась глубокой: считаем от последней возможной позиции
        const maxScroll = Math.max(0, gridTop + layout.total - area.clientHeight);
        const scrollTop = Math.min(area.scrollTop, maxScroll);
        const relative = Math.max(0, scrollTop - gridTop);
        let first = Math.max(0, rowAt(layout.tops, relative) - overscanRows);
        let last = Math.min(rows, firstRowAt(layout.tops, relative + area.clientHeight) + overscanRows);
        // Ряд с клавиатурным фокусом не убирается из DOM вместе с соседями: иначе ссылка в нём
        // удалится, и фокус вернётся к body — пользователь потеряет место в навигации
        const focused = focusedRowRef.current;
        if (focused !== null && focused >= 0 && focused < rows) {
            first = Math.min(first, Math.max(0, focused - 1));
            last = Math.max(last, Math.min(rows, focused + 2));
        }
        const columns = layout.columns;
        const columnWidth = layout.columnWidth;
        // Одинаковое окно не должно перерисовывать список
        setWindow((prev) => (prev.first === first && prev.last === last && prev.columns === columns && prev.columnWidth === columnWidth
            ? prev
            : { columns, columnWidth, first, last }));
    }, [overscanRows]);

    /** Положение сетки в координатах содержимого; читается при монтировании и изменении размера. */
    const measureGridTop = useCallback(() => {
        const outerElement = outer;
        const area = areaRef.current;
        if (!outerElement || !area) {
            return;
        }
        gridTopRef.current = outerElement.getBoundingClientRect().top - area.top + area.scrollTop;
    }, [outer]);

    const rebuild = useCallback(() => {
        const outerElement = outer;
        if (!outerElement) {
            return;
        }
        const width = outerElement.clientWidth;
        const columns = Math.max(1, Math.floor((width + gap) / (minColumnWidth + gap)));
        const columnWidth = Math.max(0, (width - gap * (columns - 1)) / columns);
        measureGridTop();
        const previous = layoutRef.current;
        const next = buildLayout(columns, columnWidth);
        layoutRef.current = next;
        // Высоты и отступы рядов читаются из раскладки при рендере: если они изменились, а окно
        // осталось прежним (например, после загрузки шрифта изменились оценки), перерисовка
        // не случится сама — распорки останутся старыми
        if (previous.total !== next.total || previous.columns !== next.columns
            || previous.columnWidth !== next.columnWidth || previous.heights.length !== next.heights.length) {
            setRevision((value) => value + 1);
        }
        update();
    }, [outer, gap, minColumnWidth, buildLayout, measureGridTop, update]);

    // Ссылки обновляются после фиксации рендера, а не во время него; эффект объявлен первым,
    // поэтому пересчёт раскладки ниже уже видит текущие оценки и ключи
    useLayoutEffect(() => {
        estimateRef.current = estimateItemHeight;
        keyRef.current = keyOf;
    });

    // Список может прийти раньше, чем сетка смонтируется (пока показывалась «Загрузка»): тогда длина
    // списка уже не изменится, и раскладку нужно считать в момент появления самого элемента.
    useLayoutEffect(() => {
        if (!outer) {
            return;
        }
        const area = findScrollArea(outer);
        areaRef.current = area;
        // Смена фильтра: результаты показываются с начала, даже если список был прокручен вглубь.
        // Делается по ранее измеренному положению сетки, до нового замера в rebuild.
        const reset = resetRef.current;
        if (reset.seen && !Object.is(reset.key, resetScrollKey) && area.scrollTop > gridTopRef.current) {
            area.scrollTop = gridTopRef.current;
        }
        reset.key = resetScrollKey;
        reset.seen = true;
        rebuild();
        const onResize = () => {
            rebuild();
        };
        const onFocusIn = (event: FocusEvent) => {
            const row = (event.target as Element | null)?.closest?.('[data-virtual-row]');
            focusedRowRef.current = row ? Number((row as HTMLElement).dataset.virtualRow) : null;
        };
        const onFocusOut = (event: FocusEvent) => {
            // focusout приходит до focusin на новом месте: фокус ушёл из сетки целиком, только если
            // новый адрес — не внутри неё
            if (!(event.relatedTarget instanceof Node) || !outer.contains(event.relatedTarget)) {
                focusedRowRef.current = null;
            }
        };
        area.target.addEventListener('scroll', update, { passive: true });
        window.addEventListener('resize', onResize);
        outer.addEventListener('focusin', onFocusIn);
        outer.addEventListener('focusout', onFocusOut);
        const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(onResize);
        observer?.observe(outer);
        return () => {
            area.target.removeEventListener('scroll', update);
            window.removeEventListener('resize', onResize);
            outer.removeEventListener('focusin', onFocusIn);
            outer.removeEventListener('focusout', onFocusOut);
            observer?.disconnect();
            areaRef.current = null;
        };
    }, [outer, items, rebuild, update, version, resetScrollKey]);

    // После отрисовки ряды получают настоящую высоту: если она отличается от оценки, запоминаем её
    // и пересчитываем раскладку до показа кадра, сохраняя положение видимых рядов. Зависимости —
    // то, что меняет сами ряды в DOM; смена только распорок новый замер не требует.
    useLayoutEffect(() => {
        const layout = layoutRef.current;
        const area = areaRef.current;
        if (!outer || !area || layout.heights.length === 0) {
            return;
        }
        let changed = false;
        outer.querySelectorAll<HTMLElement>('[data-virtual-row]').forEach((element) => {
            const row = Number(element.dataset.virtualRow);
            const assumed = layout.heights[row];
            const key = layout.keys[row];
            const height = element.getBoundingClientRect().height;
            if (key !== undefined && assumed !== undefined && height >= 1 && Math.abs(height - assumed) > 0.5) {
                measuredRef.current.set(key, height);
                changed = true;
            }
        });
        if (!changed) {
            return;
        }
        const visible = rowAt(layout.tops, Math.max(0, area.scrollTop - gridTopRef.current));
        const before = layout.tops[visible] ?? 0;
        const next = buildLayout(layout.columns, layout.columnWidth);
        layoutRef.current = next;
        // Окно могло не измениться, а высоты распорок — изменились: перерисовываем и их
        setRevision((value) => value + 1);
        // Ряды над видимыми изменили высоту: сдвигаем прокрутку на ту же величину
        const after = next.tops[visible] ?? 0;
        if (after !== before) {
            area.scrollTop = area.scrollTop + (after - before);
        }
        update();
    }, [outer, items, window_, buildLayout, update]);

    const columns = window_.columns;
    const rowStyle = useCallback((row: VirtualRow<T>): CSSProperties => ({
        display: 'grid',
        gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))`,
        columnGap: gap,
        rowGap: gap,
        marginBottom: row.index === layoutRef.current.heights.length - 1 ? 0 : gap,
    }), [columns, gap]);

    const layout = layoutRef.current;
    const { first, last } = window_;
    const hasRows = layout.heights.length > 0 && first < last;
    const rows: VirtualRow<T>[] = [];
    for (let row = first; row < last; row += 1) {
        rows.push({ index: row, key: layout.keys[row] ?? String(row), items: items.slice(row * columns, Math.min(items.length, (row + 1) * columns)) });
    }
    return {
        outerRef,
        rows,
        top: hasRows ? layout.tops[first] ?? 0 : 0,
        // tops[last] уже включает отступ под последним отрисованным рядом
        bottom: hasRows && last < layout.tops.length - 1 ? layout.total - (layout.tops[last] ?? 0) : 0,
        columns,
        rowStyle,
        // Меняется при каждом изменении раскладки, даже если окно осталось тем же
        revision,
    };
}
