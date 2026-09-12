/**
 * SuitePage — страница эксперимента /benchmark/:suiteId (макет §7): тулбар в панели
 * хедера (Экспорт ▾/Отменить…/Обновить/＋ Новый), hero со статусом/прогрессом/строкой
 * внимания, hero-cond (гейты · судья · проект · N/N запусков), матрица «задачи ×
 * кандидаты» (в шапках колонок — Σ-скор + дельта к эталону и Σ-метрики; в лейбле
 * строки — чипы сильной/слабой метрики задачи), легенда.
 * Составные части hero/матрицы (HeroWorkBar/CondChips/RowAttention/MatrixCell) —
 * локальные функции файла, других потребителей у них нет.
 */

import { useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { Alert, Button, Card, Dropdown, Result, Spin, Tooltip, message } from 'antd';
import type { CellDto, ExportFormat, GatesMode, SuiteDetails, SuiteStatus, VariantConfig } from '../../model/types';
import { MERGE_THRESHOLD, candColor, candGlyph, gatesI18nKey } from '../../model/constants';
import { HeaderActionsPortal } from '@app/shell';
import { dateNoYear, flowPin, fmtScore, needsHuman, scoreColor, taskWinnerKeys, workSquareState } from '../../model/derived';
import { useSuite } from '../../hooks/useSuite';
import { CellDrawer } from '../cell/CellDrawer';
import { CandChips } from '../registry/CandChips';
import { SuiteStatusIcon } from '../registry/SuiteStatusIcon';
import { AxStrip } from './AxStrip';
import { DiffChip } from '../DiffChip';
import { ALink } from '../ALink';
import { M_COLORS, MetricChips, MetricSumChips, type VariantSumMetrics } from './MetricChips';
import { ScoreBadge } from './ScoreBadge';
import '../bench.css';

const MUTED: ReadonlySet<SuiteStatus> = new Set(['failed', 'cancelled']);
const CONFIRM_TIMEOUT_MS = 5_000;
const EXPORT_ITEMS: Array<{ key: ExportFormat; labelKey: string }> = [
  { key: 'summary_csv', labelKey: 'bench.suite.exportSummaryCsv' },
  { key: 'judge_json', labelKey: 'bench.suite.exportJudgeJson' },
];

interface DrawerState {
  cellId: string;
  tab: 'judge' | 'human';
  preselectMetric: string | null;
}

/** Условия эксперимента в hero-cond (макет §7.3): гейты · судья · проект · N/N запусков. */
function CondChips({ suite }: { suite: SuiteDetails }): JSX.Element {
  const { t } = useTranslation();
  const gates = gatesI18nKey(suite.gates as GatesMode);
  const runs = suite.shape.tasks * suite.shape.variants;
  return (
    <div className="hero-cond">
      <Tooltip title={t(`bench.gates.${gates}Hint`)}>
        <span className="cond">
          {t('bench.suite.condGates')} · {t(`bench.gates.${gates}`)}
        </span>
      </Tooltip>
      <Tooltip title={t('bench.suite.condJudgeHint')}>
        <span className="cond">
          {t('bench.suite.condJudge')} · <code>{suite.judgeFlow}</code>
        </span>
      </Tooltip>
      {suite.project ? (
        <Tooltip title={t('bench.suite.condProjectHint')}>
          <span className="cond">
            {t('bench.suite.condProject')} · {suite.project}
          </span>
        </Tooltip>
      ) : null}
      <span className="cond runcount">
        {suite.shape.tasks} {t('bench.plural.tasks', { count: suite.shape.tasks })}
        {' · '}
        {suite.shape.variants} {t('bench.plural.variants', { count: suite.shape.variants })}
        {' · '}
        {suite.doneCount}/{runs} {t('bench.plural.runs', { count: runs })}
        {suite.status === 'failed' && suite.doneCount < runs ? (
          <>
            {' '}
            <span className="brk">{t('bench.suite.brk')}</span>
          </>
        ) : null}
      </span>
    </div>
  );
}

/**
 * Строка внимания hero (макет §4.7 rowattn): ✎ требуют человека · ⚖ judge_failed ·
 * ? свойств без данных; ссылки открывают дровер первой клетки (для needsHuman —
 * сразу на табе «Человек» с преседектом метрики).
 */
function RowAttention({ suite, onOpenCell, onRerunJudges }: { suite: SuiteDetails; onOpenCell: (cell: CellDto, opts?: { humanTab?: boolean }) => void; onRerunJudges: (cells: CellDto[]) => void }): JSX.Element | null {
  const { t } = useTranslation();
  const humanCells = suite.cells.filter((c) => needsHuman(c.judgeOut));
  const jfCells = suite.cells.filter((c) => c.judge.failed);
  const unk = suite.cells.reduce((s, c) => s + c.nUnknown, 0);
  if (!humanCells.length && !jfCells.length && !unk) return null;

  const cellNames = (cells: CellDto[]): string =>
    cells
      .map((c) => suite.tasks.find((task) => task.id === c.taskId)?.taskKey ?? c.taskId)
      .join(' · ');

  return (
    <div className="rowattn">
      {humanCells.length > 0 && (
        <Tooltip title={t('bench.suite.attnHumanHint', { cells: cellNames(humanCells) })}>
          <ALink onClick={() => onOpenCell(humanCells[0]!, { humanTab: true })}>✎ {t('bench.suite.attnHuman')} {humanCells.length}</ALink>
        </Tooltip>
      )}
      {humanCells.length > 0 && (jfCells.length > 0 || unk > 0) && ' · '}
      {jfCells.length > 0 && (
        <Tooltip title={t('bench.suite.attnJudgeFailedHint')}>
          <ALink onClick={() => onOpenCell(jfCells[0]!)}>⚖ {t('bench.suite.attnJudgeFailed')} {jfCells.length}</ALink>
        </Tooltip>
      )}
      {jfCells.length > 0 && (
        <>
          {' · '}
          <ALink onClick={() => onRerunJudges(jfCells)}>⟳ {t('bench.suite.attnJudgeFailedRerun')}</ALink>
        </>
      )}
      {jfCells.length > 0 && unk > 0 && ' · '}
      {unk > 0 && (
        <Tooltip title={t('bench.suite.attnUnknownHint')}>
          <span className="hint">? {t('bench.suite.attnUnknown')} {unk}</span>
        </Tooltip>
      )}
    </div>
  );
}

/** Легенда деталки: глифы, судейские квадраты, шкала и метрики — живыми цветами. */
function SuiteLegend(): JSX.Element {
  const { t } = useTranslation();
  return (
    <div className="legend-note">
      <div>
        <span className="lgly">● ■ ◆ ✦ ⬢</span> — {t('bench.suite.legendGlyphs')}
      </div>
      <div>{t('bench.suite.legendJudgeSquares')}</div>
      <div>
        {t('bench.suite.legendScale')}{' '}
        <b style={{ color: scoreColor(5) }}>4.8–5</b>
        {' · '}
        <b style={{ color: scoreColor(4.2) }}>4–4.8</b>
        {' · '}
        <b style={{ color: scoreColor(3.2) }}>3–4</b>
        {' · '}
        <b style={{ color: scoreColor(1) }}>0–3</b>
        {' · '}
        {t('bench.suite.legendWin')}
      </div>
      <div>
        {t('bench.suite.legendMetricsIntro')}{' '}
        <b style={{ color: M_COLORS.tokOut }}>{t('bench.suite.legendMOut')}</b>
        {' · '}
        <b style={{ color: M_COLORS.tokIn }}>{t('bench.suite.legendMIn')}</b>
        {' · '}
        <b style={{ color: M_COLORS.tokCached }}>{t('bench.suite.legendMCached')}</b>
        {' · '}
        <b style={{ color: M_COLORS.dur }}>{t('bench.suite.legendMDur')}</b>
      </div>
    </div>
  );
}

const CELL_ICONS: Record<string, { mark: string; color: string; titleKey: string; withCode?: boolean }> = {
  done: { mark: '✓', color: '#389e0d', titleKey: 'bench.cell.icDone' },
  failed: { mark: '✕', color: '#cf1322', titleKey: 'bench.cell.icFailed', withCode: true },
  skipped: { mark: '−', color: '#8c8c8c', titleKey: 'bench.cell.icSkipped', withCode: true },
};

/**
 * Hero-WorkBar страницы эксперимента: квадрат j сегмента i закрашивается по
 * статусу клетки (task_j × variant_i) — счётчик byCand «первые n готовы» врёт,
 * когда задачи завершаются не по порядку. Реестровый WorkBar (без клеток)
 * остаётся на счётчике; при M×K ≥ 100 квадраты сливаются в линии — там счётчик
 * корректен. Цвета failed/skipped — как иконки этих же статусов в матрице.
 */
function HeroWorkBar({ suite, variants, cellMap, onOpenCell }: {
  suite: SuiteDetails;
  variants: VariantConfig[];
  cellMap: Map<string, CellDto>;
  onOpenCell: (cell: CellDto) => void;
}): JSX.Element {
  const { t } = useTranslation();
  const live = suite.status === 'running' || suite.status === 'evaluating';
  const M = suite.shape.tasks;
  const merged = M * suite.shape.variants >= MERGE_THRESHOLD;

  return (
    <div className="workbar">
      {variants.map((v) => {
        const glyph = candGlyph(v.ordinal);
        const color = candColor(v.ordinal);
        const track = live ? `${color}2e` : '#eef0f3';
        const done = suite.byCand[v.ordinal] ?? 0;
        const segTitle = t('bench.common.workbarSegHint', { glyph, done, total: M });
        if (merged) {
          return (
            <Tooltip key={v.key} title={segTitle}>
              <div className="seg prop">
                <div
                  className="pf"
                  style={{ width: `${Math.round((done / M) * 1000) / 10}%`, background: color }}
                />
                {live && done < M && <div className="pf-edge" style={{ background: `${color}91` }} />}
                <div className="pf-track" style={{ background: track }} />
              </div>
            </Tooltip>
          );
        }
        return (
          <Tooltip key={v.key} title={segTitle}>
            <div className="seg">
              {suite.tasks.map((task) => {
                const cell = cellMap.get(`${v.key} ${task.id}`);
                const state = workSquareState(cell?.status);
                const run = live && state === 'run';
                const bg =
                  state === 'done'
                    ? color
                    : state === 'failed'
                      ? CELL_ICONS.failed!.color
                      : state === 'skipped'
                        ? CELL_ICONS.skipped!.color
                        : run
                          ? `${color}91`
                          : track;
                return (
                  <div
                    key={task.id}
                    className={`sq${run ? ' live' : ''}`}
                    style={{ background: bg, cursor: 'pointer' }}
                    role="button"
                    tabIndex={0}
                    aria-label={t('bench.common.workbarSqHint', { taskId: task.taskKey })}
                    onClick={() => {
                      if (cell) onOpenCell(cell);
                    }}
                    onKeyDown={(event) => {
                      if (event.key === 'Enter' || event.key === ' ') {
                        event.preventDefault();
                        if (cell) onOpenCell(cell);
                      }
                    }}
                  />
                );
              })}
            </div>
          </Tooltip>
        );
      })}
    </div>
  );
}

/** Клетка матрицы (макет §7.5): бейдж балла (+кольцо победы строки), чипы метрик,
 * статус-иконка; row2 — лента судьи (или «пишет вердикт»). Клик — дровер клетки. */
function MatrixCell({ cell, winnerColor, onOpen }: { cell: CellDto | undefined; winnerColor: string | null; onOpen: (cell: CellDto) => void }): JSX.Element {
  const { t } = useTranslation();
  if (!cell) {
    return (
      <td>
        <span className="hint">—</span>
      </td>
    );
  }
  const icon = CELL_ICONS[cell.status];
  const evaluating = cell.status === 'evaluating';
  return (
    <td>
      <button
        type="button"
        className={`cell-btn${evaluating ? ' eval' : ''}`}
        onClick={() => onOpen(cell)}
      >
        <span className="row1">
          <ScoreBadge score={cell.agg} ringColor={winnerColor} />
          {cell.metrics ? <MetricChips metrics={cell.metrics} /> : null}
          {icon ? (
            <Tooltip title={icon.withCode ? t(icon.titleKey, { code: cell.errorCode ?? '' }) : t(icon.titleKey)}>
              <span className="cell-ic" style={{ color: icon.color }}>
                {icon.mark}
              </span>
            </Tooltip>
          ) : evaluating ? (
            <span className="cell-ic">
              <span className="dot" />
            </span>
          ) : null}
        </span>
        <span className="row2">
          <AxStrip judgeOut={cell.judgeOut} status={cell.status} judgeFailed={cell.judge.failed} />
          {evaluating ? <span className="hint">{t('bench.cell.evaluating')}</span> : null}
        </span>
      </button>
    </td>
  );
}

export function SuitePage(): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { suiteId } = useParams<{ suiteId: string }>();
  const vm = useSuite(suiteId);
  const [drawer, setDrawer] = useState<DrawerState | null>(null);
  const [cancelAsk, setCancelAsk] = useState(false);
  const cancelTimer = useRef<number | null>(null);
  useEffect(
    () => () => {
      if (cancelTimer.current != null) window.clearTimeout(cancelTimer.current);
    },
    [],
  );

  const suite = vm.suite;
  const variants = useMemo<VariantConfig[]>(
    () => [...(suite?.variants ?? [])].sort((a, b) => a.ordinal - b.ordinal),
    [suite?.variants],
  );

  const openCell = (cell: CellDto, opts?: { humanTab?: boolean; preselectMetric?: string }): void => {
    setDrawer({
      cellId: cell.id,
      tab: opts?.humanTab ? 'human' : 'judge',
      preselectMetric: opts?.preselectMetric ?? null,
    });
  };

  const drawerCell = drawer ? (suite?.cells.find((c) => c.id === drawer.cellId) ?? null) : null;

  const askCancel = (): void => {
    setCancelAsk(true);
    if (cancelTimer.current != null) window.clearTimeout(cancelTimer.current);
    cancelTimer.current = window.setTimeout(() => setCancelAsk(false), CONFIRM_TIMEOUT_MS);
  };

  const doCancel = async (): Promise<void> => {
    if (cancelTimer.current != null) window.clearTimeout(cancelTimer.current);
    setCancelAsk(false);
    await vm.cancel();
  };

  const onRefresh = async (): Promise<void> => {
    if (await vm.reload()) message.success(t('bench.suite.refreshedToast'));
  };

  if (vm.loading && !suite) {
    return (
      <div className="bench-page bench-suite" style={{ minHeight: '40vh', display: 'grid', placeItems: 'center' }}>
        <Spin size="large" />
      </div>
    );
  }
  if (vm.notFound) {
    return (
      <div className="bench-page bench-suite">
        <Result
          status="404"
          title={t('bench.suite.notFoundTitle')}
          extra={<Link to="/benchmark">{t('bench.registry.title')}</Link>}
        />
      </div>
    );
  }
  if (!suite) {
    return (
      <div className="bench-page bench-suite">
        {vm.loadFailed ? <Alert type="error" showIcon message={t('bench.suite.loadFailed')} /> : null}
      </div>
    );
  }

  const active = suite.status === 'running' || suite.status === 'evaluating';
  const runs = suite.shape.tasks * suite.shape.variants;
  const sumMetrics = variants.map((v) => {
    const cells = suite.cells.filter((c) => c.variantKey === v.key && c.metrics);
    const m: VariantSumMetrics = { tokIn: 0, tokOut: 0, tokCached: 0, sumDurationMs: 0 };
    for (const c of cells) {
      m.tokIn += c.metrics!.tokIn;
      m.tokOut += c.metrics!.tokOut;
      m.tokCached += c.metrics!.tokCached;
      m.sumDurationMs += c.metrics!.durationMs;
    }
    return cells.length ? m : null;
  });

  return (
    <div className={`bench-page bench-suite${MUTED.has(suite.status) ? ' term' : ''}`}>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls bench-header-controls">
          <Dropdown
            menu={{
              items: EXPORT_ITEMS.map((i) => ({ key: i.key, label: t(i.labelKey) })),
              onClick: ({ key }) => void vm.exportAs(key as ExportFormat),
            }}
          >
            <Button title={t('bench.suite.exportHint')}>{t('bench.suite.exportButton')}</Button>
          </Dropdown>
          {active ? (
            cancelAsk ? (
              <span className="wiz-confirm">
                <span className="ask">{t('bench.suite.cancelAsk')}</span>
                <Button size="small" danger onClick={() => void doCancel()}>
                  {t('bench.suite.cancelYes')}
                </Button>
                <Button size="small" onClick={() => setCancelAsk(false)}>
                  {t('bench.suite.cancelNo')}
                </Button>
              </span>
            ) : (
              <Button danger title={t('bench.suite.cancelHint')} onClick={askCancel}>
                {t('bench.suite.cancel')}
              </Button>
            )
          ) : null}
          <Button loading={vm.loading} onClick={() => void onRefresh()}>
            {t('bench.suite.refresh')}
          </Button>
          <Button type="primary" onClick={() => navigate('/benchmark/new')}>
            {t('bench.suite.newSuite')}
          </Button>
        </div>
      </HeaderActionsPortal>

      <div className={`hero solid${MUTED.has(suite.status) ? ' muted' : ''}`}>
        <div className="hero-row">
          <div>
            <SuiteStatusIcon status={suite.status} />
          </div>
          <div>
            <div className="hero-name">{suite.name}</div>
            <div className="bench-hint">
              <span className="sc-shape" title={t('bench.common.scaleHint')}>
                {suite.shape.variants}×{suite.shape.tasks}
              </span>
              {' · '}
              <b>
                {runs} {t('bench.plural.runs', { count: runs })}
              </b>
              {' · '}
              {suite.author}
              {' · '}
              {dateNoYear(suite.createdAt)}
            </div>
          </div>
          <div>
            <HeroWorkBar suite={suite} variants={variants} cellMap={vm.cellMap} onOpenCell={openCell} />
            <CandChips
              status={suite.status}
              avgByCand={suite.avgByCand}
              nReady={suite.nReady}
              tasksTotal={suite.shape.tasks}
            />
            <RowAttention suite={suite} onOpenCell={openCell} onRerunJudges={(cells) => void vm.rerunJudgesBulk(cells.map((c) => c.id))} />
          </div>
        </div>
        <CondChips suite={suite} />
      </div>

      <Card title={t('bench.suite.matrixTitle')}>
        <table className="tbl matrix">
          <thead>
            <tr>
              <th className="task-col">{t('bench.suite.matrixColTask')}</th>
              {variants.map((v, i) => {
                const avg = suite.avgByCand[i] ?? null;
                return (
                  <th key={v.key}>
                    <div className="vhead">
                      <span className="gly" style={{ color: candColor(v.ordinal) }}>
                        {candGlyph(v.ordinal)}
                      </span>
                      {v.label}
                    </div>
                    <div className="vmeta">
                      {flowPin(v.flow, v.version)}
                      {v.model ? ` · ${v.model}` : (
                        <Tooltip title={t('bench.suite.modelDefaultHint')}>
                          <span>{` · ${t('bench.suite.modelDefault')}`}</span>
                        </Tooltip>
                      )}
                    </div>
                    {avg != null ? (
                      <div className="vavg">
                        <span className="vavg-score" style={{ color: scoreColor(avg) }}>
                          {fmtScore(avg)}
                        </span>
                        <span className="vavg-delta">{t('bench.suite.scoreOutOf5')}</span>
                      </div>
                    ) : null}
                    {sumMetrics[i] ? <MetricSumChips metrics={sumMetrics[i]!} /> : null}
                  </th>
                );
              })}
            </tr>
          </thead>
          <tbody>
            {suite.tasks.map((task) => {
              const rowCells = variants.map((v) => vm.cellMap.get(`${v.key} ${task.id}`));
              const winner = taskWinnerKeys(rowCells);
              return (
                <tr key={task.id}>
                  <td className="task-cell">
                    <div className="task-key">{task.taskKey}</div>
                    <div className="task-title">{task.title}</div>
                    <DiffChip diff={task.diff} />
                  </td>
                  {rowCells.map((cell, i) => (
                    <MatrixCell
                      key={variants[i]!.key}
                      cell={cell}
                      winnerColor={
                        cell && cell.agg != null && winner?.includes(cell.variantKey)
                          ? candColor(variants[i]!.ordinal)
                          : null
                      }
                      onOpen={openCell}
                    />
                  ))}
                </tr>
              );
            })}
          </tbody>
        </table>
      </Card>
      <SuiteLegend />

      {drawer && drawerCell ? (
        <CellDrawer
          suite={suite}
          cell={drawerCell}
          winnerColor={(() => {
            const row = variants.map((v) => vm.cellMap.get(`${v.key} ${drawerCell.taskId}`));
            const winner = taskWinnerKeys(row);
            if (drawerCell.agg == null || !winner?.includes(drawerCell.variantKey)) return null;
            const v = variants.find((x) => x.key === drawerCell.variantKey);
            return v ? candColor(v.ordinal) : null;
          })()}
          initialTab={drawer.tab}
          preselectMetric={drawer.preselectMetric}
          onClose={() => setDrawer(null)}
          onOverride={vm.override}
          onRerun={vm.rerun}
          onRerunJudge={vm.rerunJudge}
        />
      ) : null}
    </div>
  );
}

export default SuitePage;
