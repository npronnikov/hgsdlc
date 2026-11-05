/**
 * SuitePage — страница эксперимента /benchmark/:suiteId (макет §7): тулбар в панели
 * хедера (Экспорт ▾/Отменить…/Обновить/＋ Новый), hero со статусом/строкой внимания,
 * hero-cond (гейты · судья · проект · N/N запусков), матрица в стиле мастера
 * (Card без заголовка; угловая ячейка задаёт оси: вправо — кандидаты, вниз —
 * задачи; в шапках колонок — Σ-скор и Σ-метрики).
 * Составные части hero/матрицы (CondChips/RowAttention/MatrixCell) —
 * локальные функции файла, других потребителей у них нет.
 */

import { useEffect, useMemo, useRef, useState, type CSSProperties } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { Alert, Button, Card, Dropdown, Result, Select, Spin, Switch, Tooltip, message } from 'antd';
import type { CellDto, ExportFormat, GatesMode, SuiteDetails, SuiteStatus, VariantConfig } from '../../model/types';
import { candColor, candGlyph, gatesI18nKey } from '../../model/constants';
import { HeaderActionsPortal } from '@app/shell';
import { ErrorSummary } from '@shared/index';
import { dateNoYear, flowPin, fmtScore, needsHuman, scoreColor } from '../../model/derived';
import { useSuite } from '../../hooks/useSuite';
import { CellDrawer } from '../cell/CellDrawer';
import { SuiteStatusIcon } from '../registry/SuiteStatusIcon';
import { AxStrip } from './AxStrip';
import { DiffChip } from '../DiffChip';
import { ALink } from '../ALink';
import { MetricChips, MetricSumChips, type VariantSumMetrics } from './MetricChips';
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

/** Условия эксперимента в hero-cond (макет §7.3): проект · гейты · судья. */
function CondChips({ suite }: { suite: SuiteDetails }): JSX.Element {
  const { t } = useTranslation();
  const gates = gatesI18nKey(suite.gates as GatesMode);
  return (
    <div className="hero-cond">
      {suite.project ? (
        <Tooltip title={t('bench.suite.condProjectHint')}>
          <span className="cond">
            {t('bench.suite.condProject')} · {suite.project}
          </span>
        </Tooltip>
      ) : null}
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
      <span className="cond meta-right">
        {suite.author} · {dateNoYear(suite.createdAt)}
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

const CELL_ICONS: Record<string, { mark: string; color: string; titleKey: string; withCode?: boolean }> = {
  done: { mark: '✓', color: '#389e0d', titleKey: 'bench.cell.icDone' },
  failed: { mark: '✕', color: '#cf1322', titleKey: 'bench.cell.icFailed', withCode: true },
  skipped: { mark: '−', color: '#8c8c8c', titleKey: 'bench.cell.icSkipped', withCode: true },
};

/** Прогресс в правой панели hero: счётчик ранов «done / total» и мета —
 * сколько в бенчмарке кандидатов и задач. */
function HeroProgress({ suite }: { suite: SuiteDetails }): JSX.Element {
  const { t } = useTranslation();
  const total = suite.shape.tasks * suite.shape.variants;
  return (
    <div className="hero-prog">
      <span className="cnt">
        <b>{suite.doneCount}</b>
        <span className="rest"> / {total}</span>
      </span>
      <span className="meta">
        {suite.shape.variants} {t('bench.plural.variants', { count: suite.shape.variants })}
        {' · '}
        {suite.shape.tasks} {t('bench.plural.tasks', { count: suite.shape.tasks })}
      </span>
    </div>
  );
}

/** Клетка матрицы (макет §7.5): бейдж балла (+кольцо победы строки), чипы метрик,
 * статус-иконка; row2 — лента судьи (или «пишет вердикт»). Клик — дровер клетки. */
function MatrixCell({ cell, onOpen, tokens }: { cell: CellDto | undefined; onOpen: (cell: CellDto) => void; tokens: boolean }): JSX.Element {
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
          <ScoreBadge score={cell.agg} />
          {cell.metrics ? <MetricChips metrics={cell.metrics} tokens={tokens} /> : null}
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
  // тогл панели «Токены»: по умолчанию чипы токенов скрыты (время остаётся)
  const [showTokens, setShowTokens] = useState(false);
  // null = фильтр не трогали, показываем всех; пустой выбор тоже = все
  const [candFilter, setCandFilter] = useState<string[] | null>(null);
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
  // видимые колонки: {v, i} — i это ordinal, по нему индексируется suite.avgByCand
  const visible = useMemo(() => {
    const all = variants.map((v, i) => ({ v, i }));
    if (!candFilter) return all;
    const filtered = all.filter(({ v }) => candFilter.includes(v.key));
    return filtered.length ? filtered : all;
  }, [variants, candFilter]);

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
  const sumMetrics = visible.map(({ v }) => {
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
      {!drawer && vm.saveFeedback.summaryError ? (
        <ErrorSummary error={vm.saveFeedback.summaryError} fallback={t('bench.suite.loadFailed')} />
      ) : null}
      <HeaderActionsPortal>
        <div className="page-header page-header-controls bench-header-controls">
          {variants.length > 2 && (
            <Select
              mode="multiple"
              className="cand-filter"
              maxTagCount="responsive"
              title={t('bench.suite.candFilterHint')}
              placeholder={t('bench.suite.candFilterAll')}
              value={candFilter ?? variants.map((v) => v.key)}
              onChange={(keys: string[]) => setCandFilter(keys.length ? keys : null)}
              options={variants.map((v) => ({ value: v.key, label: `${candGlyph(v.ordinal)} ${v.label}` }))}
            />
          )}
          <label className="tokens-toggle" title={t('bench.suite.tokensToggleHint')}>
            <span>{t('bench.suite.tokensToggle')}</span>
            <Switch
              size="small"
              checkedChildren={t('bench.suite.tokensOn')}
              unCheckedChildren={t('bench.suite.tokensOff')}
              checked={showTokens}
              onChange={setShowTokens}
            />
          </label>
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

      <div className="hero-cards">
        <Card className={`wiz-card prog-card${active ? ' live' : ''}${suite.status === 'completed' ? ' done' : ''}${suite.status === 'failed' ? ' failed' : ''}${MUTED.has(suite.status) ? ' muted' : ''}`}>
          <HeroProgress suite={suite} />
        </Card>
        <Card className="wiz-card hero-card">
          <div className={`hero${MUTED.has(suite.status) ? ' muted' : ''}`}>
            <div className="hero-row">
              <SuiteStatusIcon status={suite.status} />
              <div className="hero-name">{suite.name}</div>
            </div>
            <RowAttention suite={suite} onOpenCell={openCell} onRerunJudges={(cells) => void vm.rerunJudgesBulk(cells.map((c) => c.id))} />
            <CondChips suite={suite} />
          </div>
        </Card>
      </div>

      <Card className="wiz-card matrix-card">
        <div className="tbl-scroll">
        <table
          className="tbl matrix"
          style={{ '--k': variants.length, '--cand-min': showTokens ? '360px' : '180px' } as CSSProperties}
        >
          <thead>
            <tr>
              <th className="task-col axis">
                <span className="ax-cand">{t('bench.suite.axisCand')}</span>
                <span className="ax-task">{t('bench.suite.axisTask')}</span>
              </th>
              {visible.map(({ v, i }) => {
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
                    <div className="vavg">
                      <span
                        className="vavg-score"
                        style={avg != null ? { color: scoreColor(avg) } : undefined}
                      >
                        {avg != null ? fmtScore(avg) : '—'}
                      </span>
                      {avg != null && <span className="vavg-delta">{t('bench.suite.scoreOutOf5')}</span>}
                      {sumMetrics[i] ? (
                        <MetricSumChips metrics={sumMetrics[i]!} tokens={showTokens} />
                      ) : (
                        <span className="vavg-delta">—</span>
                      )}
                    </div>
                  </th>
                );
              })}
            </tr>
          </thead>
          <tbody>
            {suite.tasks.map((task) => {
              const rowCells = visible.map(({ v }) => vm.cellMap.get(`${v.key} ${task.id}`));
              return (
                <tr key={task.id}>
                  <td className="task-cell">
                    <div className="task-key">{task.taskKey}</div>
                    <div className="task-title">{task.title}</div>
                    <DiffChip diff={task.diff} />
                  </td>
                  {rowCells.map((cell, i) => (
                    <MatrixCell key={visible[i]!.v.key} cell={cell} onOpen={openCell} tokens={showTokens} />
                  ))}
                </tr>
              );
            })}
          </tbody>
        </table>
        </div>
      </Card>

      {drawer && drawerCell ? (
        <CellDrawer
          suite={suite}
          cell={drawerCell}
          initialTab={drawer.tab}
          preselectMetric={drawer.preselectMetric}
          onClose={() => {
            setDrawer(null);
            vm.saveFeedback.clear();
          }}
          onOverride={vm.override}
          overrideFeedback={vm.saveFeedback}
          onRerun={vm.rerun}
          onRerunJudge={vm.rerunJudge}
        />
      ) : null}
    </div>
  );
}

export default SuitePage;
