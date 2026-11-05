/**
 * CellDrawer — дровер клетки (макет §8): табы Судья/Человек, вердикт судьи
 * (динамические метрики) + блок «почему проиграл» против победителя строки,
 * override-форма (балл ≠ 5 требует комментария), футер — две split-кнопки
 * [Открыть ран задачи|↻][Открыть ран судьи|↻]; подтверждения перезапуска —
 * инлайн-морфы 5с (§10.1).
 */

import { useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { Alert, Drawer, Tooltip, message } from 'antd';
import { useAuth, ErrorSummary } from '@shared/index';
import type { ServerFeedback } from '@shared/index';
import { STATUS, candColor, candGlyph } from '../../model/constants';
import { fmtDelta, fmtScore, lossSummary, taskWinnerKeys } from '../../model/derived';
import type { CellDto, OverridePayload, SuiteDetails, VariantConfig } from '../../model/types';
import { AxStrip } from '../suite/AxStrip';
import { ScoreBadge } from '../suite/ScoreBadge';
import { ALink } from '../ALink';

const CONFIRM_TIMEOUT_MS = 5_000;

export interface CellDrawerProps {
  suite: SuiteDetails;
  cell: CellDto | null;
  initialTab?: 'judge' | 'human';
  /** преседект метрики override (слова-ссылки «требуют человека»). */
  preselectMetric?: string | null;
  onClose: () => void;
  onOverride: (cellId: string, payload: OverridePayload) => Promise<CellDto | null>;
  /** Персистентная диагностика override (сводка в дровере). */
  overrideFeedback?: ServerFeedback;
  onRerun: (cellId: string) => Promise<void>;
  onRerunJudge: (cellId: string) => Promise<void>;
}

// индекс строки, не slug(key): разные ключи судьи могут совпасть после slug
function flashRow(rowIndex: number): void {
  const el = document.getElementById(`axr-${rowIndex}`);
  if (!el) return;
  el.scrollIntoView({ block: 'center' });
  el.classList.remove('flash');
  void (el as HTMLElement).offsetWidth;
  el.classList.add('flash');
}

/** Split-блок футера «[Открыть ран …|↻]»: задача (kind='cell', primary) или судья;
 * подтверждение перезапуска — инлайн-морф 5с (§10.1); i18n-ключи open{Run,Judge}*. */
function SplitAction({ kind, ask, runId, enabled, onRun, onAsk, onConfirm, onDecline }: {
  kind: 'cell' | 'judge';
  ask: boolean;
  runId: string | null;
  enabled: boolean;
  onRun: (runId: string) => void;
  onAsk: () => void;
  onConfirm: () => void;
  onDecline: () => void;
}): JSX.Element {
  const { t } = useTranslation();
  const k = kind === 'cell' ? 'Run' : 'Judge';
  return (
    <div className="split">
      {ask ? (
        <span className="wiz-confirm">
          <span className="ask">{t(`bench.cell.rerun${k}Ask`)}</span>
          <button type="button" className="btn sm danger" onClick={onConfirm}>
            {t('bench.cell.askYes')}
          </button>
          <button type="button" className="btn sm" onClick={onDecline}>
            {t('bench.cell.askCancel')}
          </button>
        </span>
      ) : (
        <>
          <Tooltip title={enabled ? t(`bench.cell.open${k}Hint`, { runId: runId! }) : t(`bench.cell.open${k}Disabled`)}>
            <button
              type="button"
              className={kind === 'cell' ? 'btn primary' : 'btn'}
              disabled={!enabled}
              onClick={() => runId && onRun(runId)}
            >
              {t(`bench.cell.open${k}`)}
            </button>
          </Tooltip>
          <Tooltip title={enabled ? t(`bench.cell.rerun${k}Hint`) : t(`bench.cell.rerun${k}Disabled`)}>
            <button type="button" className="btn rst" disabled={!enabled} onClick={onAsk}>
              ↻
            </button>
          </Tooltip>
        </>
      )}
    </div>
  );
}

export function CellDrawer({
  suite,
  cell,
  initialTab = 'judge',
  preselectMetric,
  onClose,
  onOverride,
  overrideFeedback,
  onRerun,
  onRerunJudge,
}: CellDrawerProps): JSX.Element | null {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { user } = useAuth();
  const [tab, setTab] = useState<'judge' | 'human'>(initialTab);
  const [metricKey, setMetricKey] = useState('');
  const [score, setScore] = useState(5);
  const [comment, setComment] = useState('');
  const [rerunAsk, setRerunAsk] = useState<'cell' | 'judge' | null>(null);
  const [saving, setSaving] = useState(false);
  const askTimer = useRef<number | null>(null);
  const cellIdRef = useRef<string | null>(null);

  // при смене клетки — сброс формы; преседект метрики — разовый
  useEffect(() => {
    const id = cell?.id ?? null;
    if (cellIdRef.current !== id) {
      cellIdRef.current = id;
      setTab(initialTab);
      setScore(5);
      setComment('');
      setRerunAsk(null);
      setMetricKey(preselectMetric ?? cell?.judgeOut.find((r) => r.needsHuman && !r.human)?.key ?? '');
    }
  }, [cell, initialTab, preselectMetric]);

  // сброс зависшего таймера при ручном закрытии морфа; cleanup только на unmount —
  // иначе эффект убивает таймер, только что взведённый askRerun
  useEffect(() => {
    if (rerunAsk == null && askTimer.current != null) {
      window.clearTimeout(askTimer.current);
      askTimer.current = null;
    }
  }, [rerunAsk]);

  useEffect(
    () => () => {
      if (askTimer.current != null) window.clearTimeout(askTimer.current);
    },
    [],
  );

  const variant: VariantConfig | undefined = useMemo(
    () => suite.variants.find((v) => v.key === cell?.variantKey),
    [suite.variants, cell?.variantKey],
  );

  if (!cell || !variant) return null;

  const taskKey = suite.tasks.find((task) => task.id === cell.taskId)?.taskKey ?? cell.taskId;
  const ordinal = variant.ordinal;
  const tag = STATUS[cell.status] ?? { tone: 'plain' };
  const judgeFailed = cell.judge.failed;
  const evaluating = cell.status === 'evaluating';
  const badOverride = score !== 5 && !comment.trim();

  // «почему проиграл»: agg ниже максимума строки → сравнение с первым победителем
  const rowCells = suite.cells.filter((c) => c.taskId === cell.taskId);
  const winners = taskWinnerKeys(rowCells);
  const lostTo =
    winners && cell.agg != null && !winners.includes(cell.variantKey)
      ? rowCells.find((c) => c.agg != null && winners.includes(c.variantKey)) ?? null
      : null;
  const lossRows = lostTo ? lossSummary(cell, lostTo) : [];
  const lossWinnerLabel = lostTo
    ? suite.variants.find((v) => v.key === lostTo.variantKey)?.label ?? lostTo.variantKey
    : null;

  const askRerun = (kind: 'cell' | 'judge'): void => {
    setRerunAsk(kind);
    if (askTimer.current != null) window.clearTimeout(askTimer.current);
    askTimer.current = window.setTimeout(() => setRerunAsk(null), CONFIRM_TIMEOUT_MS);
  };

  const doRerun = async (kind: 'cell' | 'judge'): Promise<void> => {
    if (askTimer.current != null) window.clearTimeout(askTimer.current);
    setRerunAsk(null);
    onClose();
    if (kind === 'cell') await onRerun(cell.id);
    else await onRerunJudge(cell.id);
  };

  const submitOverride = async (): Promise<void> => {
    if (!metricKey || badOverride || saving) return;
    setSaving(true);
    const payload: OverridePayload = { metricKey, score, comment: comment.trim() || null };
    const updated = await onOverride(cell.id, payload);
    setSaving(false);
    if (updated) {
      const author = `human:${user?.username ?? ''}`;
      message.success(t('bench.cell.overrideToast', { key: metricKey, score, author }));
      onClose();
    }
  };

  const openRun = (runId: string): void => navigate(`/run-console?runId=${runId}`);
  const runEnabled = Boolean(cell.runId);
  const judgeRunEnabled = Boolean(cell.judge.runId) && !evaluating;

  const judgeSection = (
    <div className={`src-sec judge${judgeFailed ? ' off' : ''}`}>
      <h4>
        {t('bench.cell.judgeTitle')} · <code>{cell.judge.flow}</code>
      </h4>
      <div className="hint">{t('bench.cell.judgeHint')}</div>
      {cell.judgeOut.length === 0 ? (
        <div className="hint">
          {t('bench.cell.judgeEmpty', {
            reason: evaluating
              ? t('bench.cell.judgeEmptyWriting')
              : t('bench.cell.judgeEmptyIdle'),
          })}
        </div>
      ) : (
        <table className="axis-tbl">
          <thead>
            <tr>
              <th>{t('bench.cell.colMetric')}</th>
              <th>{t('bench.cell.colScore')}</th>
              <th>{t('bench.cell.colComment')}</th>
            </tr>
          </thead>
          <tbody>
            {cell.judgeOut.map((r, i) => (
              <tr
                key={r.key}
                id={`axr-${i}`}
                className={r.human ? 'hrow' : r.needsHuman ? 'wrow' : ''}
              >
                <td className="ax-key">{r.key}</td>
                <td>
                  {judgeFailed ? (
                    <span className="unknown-reason">{t('bench.cell.judgeFailedMark')}</span>
                  ) : (
                    <ScoreBadge score={r.score} />
                  )}
                </td>
                <td className="ax-comment">
                  {!judgeFailed && r.score == null ? (
                    <i className="hint">
                      {r.reason ?? t('bench.cell.ax.noData')}
                      {r.note ? ` — ${r.note}` : ''}
                    </i>
                  ) : (
                    <>
                      {r.author ? <code>{r.author}</code> : null}
                      {r.author ? ' — ' : ''}
                      {r.comment ?? <span className="hint">{t('bench.cell.noComment')}</span>}
                    </>
                  )}
                  {r.needsHuman && !r.human ? (
                    <>
                      {' · '}
                      <ALink
                        onClick={() => {
                          setMetricKey(r.key);
                          setTab('human');
                        }}
                      >
                        {t('bench.cell.waitsHumanLink')}
                      </ALink>
                    </>
                  ) : null}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {lossRows.length > 0 && lossWinnerLabel ? (
        <div className="loss-sec">
          <div className="loss-title">{t('bench.cell.whyLostTitle')}</div>
          <div className="hint">{t('bench.cell.whyLostHint', { winner: lossWinnerLabel })}</div>
          <div className="loss-rows">
            {lossRows.map((r) => (
              <div key={r.key} className="loss-row">
                {t('bench.cell.whyLostRow', {
                  key: r.key,
                  loser: fmtScore(r.loserScore),
                  winner: fmtScore(r.winnerScore),
                  diff: fmtDelta(r.diff),
                })}
              </div>
            ))}
          </div>
        </div>
      ) : null}
    </div>
  );

  const overrides = cell.judgeOut.filter((r) => r.human);

  const humanSection = (
    <div className="src-sec human">
      <h4>{t('bench.cell.humanTitle')}</h4>
      <div className="hint">{t('bench.cell.humanHint')}</div>
      <div className="ovr-existing">
        {overrides.length === 0
          ? t('bench.cell.humanNone')
          : overrides.map((r) => (
              <div key={r.key}>
                {r.key}: {fmtScore(r.score)} · <code>{r.author}</code>
                {r.comment ? ` — «${r.comment}»` : ''}
              </div>
            ))}
      </div>
      <div className="ovr-form">
        <label className="ovr-field">
          <span className="ovr-label">{t('bench.cell.metricLabel')}</span>
          <select
            value={metricKey}
            disabled={cell.judgeOut.length === 0}
            onChange={(e) => setMetricKey(e.target.value)}
          >
            {cell.judgeOut.length === 0 ? <option value="">—</option> : null}
            {cell.judgeOut.map((r) => (
              <option key={r.key} value={r.key}>
                {r.key}
                {r.score == null || judgeFailed ? ` — ${r.reason ?? t('bench.cell.ax.noData')}` : ''}
              </option>
            ))}
          </select>
        </label>
        <label className="ovr-field">
          <span className="ovr-label">{t('bench.cell.scoreLabel')}</span>
          <input
            type="number"
            min={0}
            max={5}
            step={0.1}
            value={score}
            onChange={(e) => setScore(Number(e.target.value))}
          />
        </label>
        <label className="ovr-field ovr-comment">
          <span className="ovr-label">
            {t('bench.cell.commentLabel')}{' '}
            <span className="hint">{t('bench.cell.commentHint')}</span>
          </span>
          <textarea
            rows={2}
            className={badOverride ? 'err' : ''}
            placeholder={t('bench.cell.commentPlaceholder')}
            value={comment}
            onChange={(e) => setComment(e.target.value)}
          />
        </label>
        <button
          type="button"
          className="btn primary"
          disabled={!metricKey || badOverride || saving}
          onClick={() => void submitOverride()}
        >
          {t('bench.cell.overrideSubmit')}
        </button>
      </div>
      {badOverride ? <div className="ovr-err">{t('bench.cell.overrideError')}</div> : null}
      {overrideFeedback?.summaryError ? (
        <ErrorSummary error={overrideFeedback.summaryError} fallback={t('bench.cell.overrideError')} />
      ) : null}
    </div>
  );

  const needsHumanRecord = cell.judgeOut.find((r) => r.needsHuman && !r.human);

  const footer = (
    <div className="drw-foot">
      <SplitAction
        kind="cell"
        ask={rerunAsk === 'cell'}
        runId={cell.runId}
        enabled={runEnabled}
        onRun={openRun}
        onAsk={() => askRerun('cell')}
        onConfirm={() => void doRerun('cell')}
        onDecline={() => setRerunAsk(null)}
      />
      <SplitAction
        kind="judge"
        ask={rerunAsk === 'judge'}
        runId={cell.judge.runId}
        enabled={judgeRunEnabled}
        onRun={openRun}
        onAsk={() => askRerun('judge')}
        onConfirm={() => void doRerun('judge')}
        onDecline={() => setRerunAsk(null)}
      />
    </div>
  );

  return (
    <Drawer
      open
      onClose={onClose}
      width={860}
      className="bench-drawer"
      title={null}
      closable={false}
      footer={footer}
    >
      <div className="drw-head">
        <div className="drw-title">
          <span className="gly" style={{ color: candColor(ordinal) }}>
            {candGlyph(ordinal)}
          </span>
          {taskKey} · {variant.label}
          {cell.attempt > 1 && <span className="hint">{t('bench.cell.attempt', { n: cell.attempt })}</span>}
        </div>
        <div className="drw-meta">
          <span className={`tag ${tag.tone}`}>{t(`bench.cell.status.${cell.status}`)}</span>
          <ScoreBadge score={cell.agg} lg />
          <AxStrip
            judgeOut={cell.judgeOut}
            status={cell.status}
            judgeFailed={judgeFailed}
            onSquareClick={(r) => {
              setTab('judge');
              const rowIndex = cell.judgeOut.findIndex((x) => x.key === r.key);
              // таблица судьи появляется после коммита таба — флэшим в следующем кадре
              requestAnimationFrame(() => requestAnimationFrame(() => flashRow(rowIndex)));
            }}
          />
          <button type="button" className="btn sm drw-close" onClick={onClose}>
            {t('bench.cell.close')}
          </button>
        </div>
      </div>
      {cell.errorCode ? (
        <Alert
          type="error"
          showIcon={false}
          message={
            <>
              <b>{cell.errorCode}</b> —{' '}
              {cell.status === 'skipped'
                ? t('bench.cell.alertSkipped')
                : t('bench.cell.alertFailed')}
            </>
          }
        />
      ) : null}
      {needsHumanRecord ? (
        <Alert
          type="warning"
          showIcon={false}
          message={
            <>
              {t('bench.cell.alertNeedsHuman', { key: needsHumanRecord.key })}{' '}
              <ALink
                onClick={() => {
                  setMetricKey(needsHumanRecord.key);
                  setTab('human');
                }}
              >
                {t('bench.cell.alertToForm')}
              </ALink>
            </>
          }
        />
      ) : null}
      <div className="tabs">
        <button type="button" className={tab === 'judge' ? 'on' : ''} onClick={() => setTab('judge')}>
          {t('bench.cell.tabJudge')}
        </button>
        <button type="button" className={tab === 'human' ? 'on' : ''} onClick={() => setTab('human')}>
          {t('bench.cell.tabHuman')}
        </button>
      </div>
      {tab === 'judge' ? judgeSection : humanSection}
    </Drawer>
  );
}
