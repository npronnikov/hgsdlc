import { act, cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { useVirtualGrid } from './useVirtualGrid';

afterEach(cleanup);

const GAP = 20;
const VIEWPORT = 600;

// jsdom не считает раскладку: высоту прокручиваемой области задаём вручную
function rememberScroller(onReady: (scroller: HTMLDivElement) => void) {
    return (element: HTMLDivElement | null) => {
        if (!element) return;
        Object.defineProperty(element, 'clientHeight', { value: VIEWPORT, configurable: true });
        Object.defineProperty(element, 'scrollHeight', { value: 1e6, configurable: true });
        onReady(element);
    };
}

function Harness({ items, estimate, overscanRows = 3, resetKey, version = 0, scrollerRef }: {
    items: number[];
    estimate: (item: number) => number;
    overscanRows?: number;
    resetKey?: string;
    version?: number;
    scrollerRef: (element: HTMLDivElement | null) => void;
}) {
    const view = useVirtualGrid(items, { estimateItemHeight: estimate, keyOf: (item) => String(item), gap: GAP, overscanRows, resetScrollKey: resetKey, version });
    return (
        <div ref={scrollerRef} tabIndex={0} style={{ overflowY: 'auto', height: VIEWPORT }} data-testid="scroller">
            <div ref={view.outerRef} data-testid="grid" data-count={items.length}>
                <div data-testid="top" style={{ height: view.top }} />
                {view.rows.map((row) => (
                    <div key={row.key} data-virtual-row={row.index} data-testid="row" style={view.rowStyle(row)}>
                        {row.items.map((item) => <a key={item} href="#card" data-testid="item">{item}</a>)}
                    </div>
                ))}
                <div data-testid="bottom" style={{ height: view.bottom }} />
            </div>
        </div>
    );
}

const items = (count: number) => Array.from({ length: count }, (_, i) => i);
const rendered = () => screen.queryAllByTestId('item').map((item) => Number(item.textContent));
const height = (testId: string) => Number((screen.getByTestId(testId) as HTMLElement).style.height.replace('px', ''));
const scrollTo = (scroller: HTMLDivElement, top: number) => {
    act(() => { scroller.scrollTop = top; scroller.dispatchEvent(new Event('scroll')); });
};

describe('useVirtualGrid', () => {
    it('renders only the rows near the viewport and keeps the full scroll height', () => {
        render(<Harness items={items(10000)} estimate={() => 390} scrollerRef={rememberScroller(() => {})} />);

        // Видны два ряда по 410px и по три ряда запаса; колонка одна: ширина в jsdom равна нулю
        expect(rendered()).toEqual([0, 1, 2, 3, 4]);
        expect(height('top')).toBe(0);
        // После последнего ряда списка отступа нет
        expect(height('bottom')).toBe((10000 - 5) * (390 + GAP) - GAP);
    });

    it('gives every row the height of its tallest item and scrolls by those heights', () => {
        const holder: { current: HTMLDivElement | null } = { current: null };
        // Колонка одна (ширина в jsdom равна нулю), чётные карточки высокие (400), нечётные низкие (200):
        // ряды чередуются, и высота прокрутки набрана из разных высот
        render(<Harness items={items(100)} estimate={(item) => (item % 2 === 0 ? 400 : 200)} overscanRows={0}
            scrollerRef={rememberScroller((element) => { holder.current = element; })} />);
        expect(height('bottom')).toBe(50 * (400 + GAP) + 50 * (200 + GAP) - GAP - (420 + 220));

        // 420 + 220 + 100: на 100px в третьем ряду, видны третий, четвёртый и начало пятого
        scrollTo(holder.current as HTMLDivElement, 740);
        expect(rendered()).toEqual([2, 3, 4]);
        expect(height('top')).toBe(640);
        expect(height('bottom')).toBe(31980 - 1700);
    });

    it('takes the real height of a rendered row and keeps the viewport in place when rows above change', () => {
        const holder: { current: HTMLDivElement | null } = { current: null };
        // Замер говорит, что каждый отрисованный ряд на самом деле 350px, а не 300px по оценке
        vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
            const row = this.hasAttribute('data-virtual-row');
            return { height: row ? 350 : 0, width: 0, top: 0, bottom: 0, left: 0, right: 0, x: 0, y: 0, toJSON: () => ({}) } as DOMRect;
        });
        render(<Harness items={items(100)} estimate={() => 300} scrollerRef={rememberScroller((element) => { holder.current = element; })} />);
        // Ряды 0–4 отрисованы и замерены; распорка снизу считает только неотрисованные ряды
        expect(height('bottom')).toBe(95 * (300 + GAP) - GAP);

        scrollTo(holder.current as HTMLDivElement, 5000);
        // Ряды 11–19 замерены по 350: три ряда над видимым (11–13) выросли на 150px, прокрутка сдвинулась на столько же
        expect(holder.current!.scrollTop).toBe(5150);
        expect(rendered()[0]).toBe(11);
        expect(height('top')).toBe(5 * 370 + 6 * 320);
        vi.restoreAllMocks();
    });

    it('starts rendering when the grid mounts after the list is already loaded', () => {
        const props = { items: items(10000), estimate: () => 390, scrollerRef: rememberScroller(() => {}) };
        const view = render(<Harness {...props} />);

        view.rerender(<Harness key="remounted" {...props} scrollerRef={props.scrollerRef} />);

        expect(rendered()).toEqual([0, 1, 2, 3, 4]);
    });

    it('scrolls back to the top when the filter key changes, but not when the list is merely reloaded', () => {
        const holder: { current: HTMLDivElement | null } = { current: null };
        const props = { items: items(100), estimate: () => 300, scrollerRef: rememberScroller((element) => { holder.current = element; }) };
        const view = render(<Harness {...props} resetKey="all" />);
        expect(holder.current!.scrollTop).toBe(0);

        // jsdom не двигает элементы при прокрутке: верх сетки в координатах окна равен минус прокрутке
        const scroller = holder.current as HTMLDivElement;
        const grid = scroller.firstElementChild as HTMLElement;
        const rect = (top: number) => ({ top, bottom: top, left: 0, right: 0, width: 0, height: 0, x: 0, y: top, toJSON: () => ({}) }) as DOMRect;
        scroller.getBoundingClientRect = () => rect(0);
        grid.getBoundingClientRect = () => rect(-scroller.scrollTop);

        scrollTo(scroller, 5000);
        // Список перечитали (создали проект), фильтр тот же: прокрутка остаётся на месте
        view.rerender(<Harness {...props} items={[...props.items, 100]} resetKey="all" />);
        expect(holder.current!.scrollTop).toBe(5000);

        view.rerender(<Harness {...props} items={[...props.items, 100]} resetKey="billing" />);
        expect(holder.current!.scrollTop).toBe(0);
        expect(rendered()[0]).toBe(0);
    });

    it('has no rows or spacers for an empty list', () => {
        render(<Harness items={[]} estimate={() => 390} scrollerRef={rememberScroller(() => {})} />);

        expect(rendered()).toEqual([]);
        expect(height('top')).toBe(0);
        expect(height('bottom')).toBe(0);
    });

    it('estimates every card once per list and never again while scrolling', () => {
        const holder: { current: HTMLDivElement | null } = { current: null };
        const estimate = vi.fn(() => 300);
        // Замер отличает отрисованные ряды от оценки: прокрутка каждый раз пересчитывает раскладку
        const spy = vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
            const row = this.hasAttribute('data-virtual-row');
            return { height: row ? 350 : 0, width: 0, top: 0, bottom: 0, left: 0, right: 0, x: 0, y: 0, toJSON: () => ({}) } as DOMRect;
        });
        try {
            render(<Harness items={items(1000)} estimate={estimate} scrollerRef={rememberScroller((element) => { holder.current = element; })} />);
            expect(estimate).toHaveBeenCalledTimes(1000);

            for (const top of [5000, 10000, 20000, 40000]) {
                scrollTo(holder.current as HTMLDivElement, top);
            }
            expect(rendered()[0]).toBeGreaterThan(20);

            expect(estimate).toHaveBeenCalledTimes(1000);
        } finally {
            spy.mockRestore();
        }
    });

    it('redraws the spacers when the layout changes but the visible rows stay the same', () => {
        const props = { items: items(100), scrollerRef: rememberScroller(() => {}), resetKey: 'all' };
        const view = render(<Harness {...props} estimate={() => 300} />);
        expect(height('bottom')).toBe(95 * (300 + GAP) - GAP);

        // Шрифт загрузился: оценки выросли, окно рядов то же самое
        view.rerender(<Harness {...props} estimate={() => 350} version={1} />);

        expect(rendered()).toEqual([0, 1, 2, 3, 4]);
        expect(height('bottom')).toBe(95 * (350 + GAP) - GAP);
    });

    it('keeps the row holding the keyboard focus mounted while the list scrolls past it', () => {
        const holder: { current: HTMLDivElement | null } = { current: null };
        render(<Harness items={items(10000)} estimate={() => 300} scrollerRef={rememberScroller((element) => { holder.current = element; })} />);
        const link = screen.getAllByTestId('item')[0] as HTMLAnchorElement;
        act(() => link.focus());
        expect(document.activeElement).toBe(link);

        scrollTo(holder.current as HTMLDivElement, 20000);

        // Ряд с фокусом остаётся в DOM, и фокус никуда не теряется
        expect(rendered()).toContain(0);
        expect(document.activeElement).toBe(link);

        // Фокус ушёл из сетки: при следующей прокрутке ряд освобождается
        act(() => holder.current!.focus());
        scrollTo(holder.current as HTMLDivElement, 20000 + 320);
        expect(rendered()).not.toContain(0);
    });
});
