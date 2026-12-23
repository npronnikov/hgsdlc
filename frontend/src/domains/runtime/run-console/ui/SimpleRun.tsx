import { useId, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Alert, Button, theme } from 'antd';
import { Link } from 'react-router-dom';
import { CommentOutlined, FileTextOutlined, SafetyOutlined, StopOutlined, CodeOutlined, ReloadOutlined, CheckCircleFilled, CloseCircleFilled, DownOutlined, ExpandOutlined, CompressOutlined, UpOutlined, BranchesOutlined, LoadingOutlined } from '@ant-design/icons';
import type { useEmbeddedChat } from '@domains/assistant';
import { publication, CopyOutput, ExternalGatePanel, RunElapsed, usePrStates, type RunLike } from '@domains/runtime/run-detail';
import { resolveRunType, formatDate, displayUserName } from '@domains/runtime/lib';
import { isRunActive } from '@shared/lib/ACTIVE_RUN_STATUSES';
import { formatStatusLabel } from '@shared/index';
import type { useDiagnosis } from '../hooks/useSimpleRun';
import { cause, confirmedCause, doneSteps, failureLine, lengthFailure, nodeTitle, type Attempt, type RunAction } from '../model/simpleRun';
import { SimpleLog, type LogView } from './SimpleLog';
import { useSimpleFeed } from '../hooks/useSimpleFeed';
import { useSimpleSplit } from '../hooks/useSimpleSplit';
import './simpleRun.css';

const RECENT_STEPS = 5;

interface Props {
  username?: string;
  chat?: ReturnType<typeof useEmbeddedChat>;
  active: boolean;
  run: RunLike;
  project: string;
  nodes: Attempt[];
  nodesStale?: boolean;
  diagnosis: ReturnType<typeof useDiagnosis>;
  staleSince?: number;
  gate: boolean;
  gateVisible: boolean;
  toggleGate: () => void;
  attach: (el: HTMLDivElement | null) => void;
  code: boolean;
  toggleCode: () => void;
  primary?: RunAction;
  editorAvailable?: boolean;
  onAction: (key: string) => void;
  onDenied?: (error: unknown) => void;
}

function Task({ run, project, children }: React.PropsWithChildren<Pick<Props, 'run' | 'project'>>) {
  const { t } = useTranslation();
  const [more, setMore] = useState(false);
  const [full, setFull] = useState(false);
  const task = run.feature_request || '';
  const files = Array.isArray(run.user_files) ? run.user_files : [];
  const heading = useRef<HTMLHeadingElement>(null);
  const [clipped, setClipped] = useState(false);
  useLayoutEffect(() => {
    const element = heading.current;
    if (!element || full) return;
    const measure = () => setClipped(element.scrollHeight > element.clientHeight + 1);
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(element);
    return () => observer.disconnect();
  }, [task, full]);
  return <section className="simple-task" data-testid="simple-task">
    <div className="simple-row simple-muted">
      <FileTextOutlined /><strong>{t('runInfo.userRequest')}</strong>{run.feature_request_preview && ' · ' + t('simpleRun.preview')}
      <CopyOutput text={task} disabled={run.feature_request_preview} label={t('runInfo.copyFullUserRequest')} compact />
      <div className="simple-spacer" />
      {children}
      <Button type="text" size="small" data-testid="simple-params" aria-expanded={more} onClick={() => setMore(!more)}>
        {t('simpleRun.parameters')}{more ? <UpOutlined /> : <DownOutlined />}
      </Button>
    </div>
    <h1 ref={heading} data-testid="simple-request" className={full ? 'is-expanded' : undefined}>
      {task || t('simpleRun.absent')}
    </h1>
    <div className="simple-row simple-muted">
      <BranchesOutlined />{t('simpleRun.flow')} <code>{run.flow_canonical_name || t('simpleRun.absent')}</code>
      {(clipped || full) && <Button size="small" type="text" data-testid="simple-expand-request"
        aria-expanded={full} onClick={() => setFull(!full)}>
        {t(full ? 'simpleRun.collapseRequest' : 'simpleRun.fullRequest')}
        {full ? <UpOutlined /> : <DownOutlined />}
      </Button>}
    </div>
    {more && <dl className="simple-facts">
      {!!files.length && <><dt>{t('runInfo.attachedFiles')}</dt><dd>{files.map(f => displayUserName(String(f))).join(', ')}</dd></>}
      <dt>{t('simpleRun.project')}</dt><dd>{project}</dd>
      {run.work_branch && run.publish_mode !== 'direct_push' && <><dt>{t('runInfo.workBranch')}</dt><dd>{run.work_branch}</dd></>}
      {run.target_branch && <><dt>{t('runInfo.targetBranch')}</dt><dd>{run.target_branch}</dd></>}
      <dt>{t('runInfo.publishMode')}</dt><dd>{run.publish_mode || '—'}</dd>
      <dt>{t('simpleRun.type')}</dt><dd>{resolveRunType(run)} · {run.launch_source === 'schedule' ? t('simpleRun.schedule') : String(run.launch_source || '—')}</dd>
      <dt>{t('simpleRun.author')}</dt><dd>{[run.created_by, run.team_name].filter(Boolean).join(' · ') || '—'}</dd>
      <dt>{t('runInfo.startedAt')}</dt><dd>{run.started_at ? formatDate(run.started_at) : '—'}</dd>
      <dt>{t('runInfo.elapsed')}</dt><dd><RunElapsed startedAt={run.started_at} finishedAt={run.finished_at} active={isRunActive(run.status || '')} /></dd>
    </dl>}
  </section>;
}

function Publication({ run, active, onDenied }: Pick<Props, 'run' | 'active' | 'onDenied'>) {
  const { t } = useTranslation();
  const { prStates } = usePrStates({ runId: run.run_id, onReadError: onDenied, enabled: active && run.publish_mode === 'pr', repeat: run.status === 'awaiting_merge' });
  return <div data-testid="simple-publication">
    {run.repositories?.map(repo => {
      const { pr, empty, branch, errorStep, local, cleared } = publication(run, repo, prStates);
      const pendingRetry = errorStep && run.status === 'waiting_publish';
      const failed = errorStep && !pendingRetry;
      return <div className="simple-publish" key={repo.alias}>
        <div className="simple-row">
          {failed ? <CloseCircleFilled className="simple-bad" /> : <BranchesOutlined />}
          <strong>{repo.alias}</strong>
          <code>{branch}{repo.pr_url && repo.target_branch && ' → ' + repo.target_branch}</code>
          {repo.publish_commit_sha && <code>{repo.publish_commit_sha.slice(0, 9)}</code>}
        </div>
        <div className="simple-row">
          {repo.pr_url && <><a href={repo.pr_url} target="_blank" rel="noreferrer">PR #{repo.pr_number}</a>
            {t(!pr || pr.unavailable ? 'runInfo.prStateUnavailable' : pr.merged ? 'runInfo.prMerged' : pr.closed ? 'runInfo.prClosed' : 'runInfo.prOpen')}</>}
          {pendingRetry ? t('simpleRun.states.waiting_publish') : failed ? t('runInfo.publishFailed') : empty ? t('simpleRun.empty') : !repo.pr_url &&
            (local ? !cleared && t('simpleRun.localNote') :
              repo.push_status === 'succeeded' ? t('simpleRun.sent') : formatStatusLabel(repo.push_status || repo.publish_status || ''))}
        </div>
      </div>;
    })}
  </div>;
}

function Failure({ run, diagnosis, nodes, primary, onAction }: Props) {
  const { t } = useTranslation();
  const [expanded, setExpanded] = useState(false);
  const node = nodes.find(n => diagnosis?.execution && n.node_execution_id === diagnosis.execution);
  const code = diagnosis?.code || run.error_code;
  const context = [diagnosis?.message, diagnosis?.evidence, diagnosis?.log].filter(Boolean).join('\n');
  const trusted = code === 'RUNTIME_CRASHED'
    ? (diagnosis?.event === 'run_crashed' ? diagnosis.evidence : undefined) : diagnosis?.message;
  const confirmed = diagnosis?.event === 'external_gate_timed_out' ? 'timeout' : confirmedCause(code, trusted ?? '');
  const reason = confirmed ?? cause(undefined, context);
  const evidence = [diagnosis?.evidence, diagnosis?.log?.trim()].filter(Boolean).join('\n') || diagnosis?.message || code || '';
  const lines = evidence.split(/\r\n|[\r\n]/);
  const length = reason === 'length' ? lengthFailure(context) : undefined;
  const first = length?.sample ?? failureLine(lines, reason);
  const sample = expanded || reason === 'unknown' ? evidence : first;
  const place = run.status === 'publish_failed' ? run.publish_error_step || t('runDetail.tabPublish')
    : run.status === 'crashed' && !diagnosis?.execution ? t('simpleRun.platform')
    : nodeTitle(run, node?.node_id || (nodes.length ? run.current_node_id : undefined))
      || t(diagnosis?.execution ? 'simpleRun.absent' : 'simpleRun.before');
  const next = primary?.key;
  if (diagnosis?.pending || diagnosis?.unavailable) return <Alert type={diagnosis.pending ? 'info' : 'warning'}
    message={t(diagnosis.pending ? 'simpleRun.diagnosing' : 'simpleRun.unavailable')}
    description={run.error_message || code}
    action={diagnosis.unavailable && <Button onClick={diagnosis.refresh}>{t('simpleRun.refresh')}</Button>} />;
  return <section className="simple-card simple-error" data-testid="simple-error">
    <div className="simple-row simple-kicker"><CloseCircleFilled className="simple-bad" />{t('simpleRun.error')} · {place}
      {node && ' · ' + t('simpleRun.attempt', { number: node.attempt_no })}</div>
    {!confirmed && reason !== 'unknown' && <p>{t('simpleRun.probable')}</p>}
    <h2>{t('simpleRun.causes.' + reason, { expected: length?.expected, actual: length?.actual })}</h2>
    {reason === 'checkout' && run.target_branch &&
      <p>{t('runInfo.targetBranch')} <code>{run.target_branch}</code></p>}
    {diagnosis?.message && !evidence.includes(diagnosis.message) && <p>{diagnosis.message}</p>}
    <div className="simple-log">
      <div className="simple-row">
        <strong className="simple-row">
          {diagnosis?.event && <span>{diagnosis.event}</span>}
          {diagnosis?.source?.split(' + ').map(source => <span key={source}>{source}</span>)}
          {!diagnosis?.source && !diagnosis?.event && t('simpleRun.platform')}
        </strong>
        <span className="simple-muted">{code}</span>
        <div className="simple-spacer" />
        <CopyOutput text={sample} label={t('simpleRun.copyFragment')} />
        {lines.length > 1 && reason !== 'unknown' && <Button type="text" size="small" onClick={() => setExpanded(!expanded)}>{t(expanded ? 'simpleRun.fold' : 'simpleRun.context')}</Button>}
      </div>
      <pre>{sample || t('simpleRun.absent')}</pre>
    </div>
    <h3>{t('simpleRun.next')}</h3>
    <p>{t('simpleRun.tips.' + reason)}</p>
    {(next === 'recover-run' || next === 'retry-node') && <p>{t('simpleRun.verifyRecovery')}</p>}
    {next === 'repeat-run' ? <Link className="simple-action" to={`/run-launch?retryRunId=${run.run_id}`}>
      <ReloadOutlined /> {t('runConsole.repeatRun')}
    </Link> : next && <Button type="text" disabled={primary?.disabled} className="simple-action" icon={<ReloadOutlined />} onClick={() => onAction(next)}>
      {t(next === 'retry-node' ? 'runConsole.retryNode' : next === 'retry-publish' ? 'runConsole.retryPublish' : 'runConsole.recoverRun')}
    </Button>}
  </section>;
}

export function SimpleRun(props: Props) {
  const { run, nodes, project, active, gate, code, attach, toggleCode, staleSince } = props;
  const { t } = useTranslation();
  const { token } = theme.useToken();
  const [large, setLarge] = useState(false);
  const layout = useSimpleSplit(props.username, props.gateVisible);
  const split = layout.wide && !!props.chat && !layout.hidden && !large;
  const chatId = useId();
  const statusId = useId();
  const toggleLabel = t(layout.hidden ? 'simpleRun.showChat' : 'simpleRun.hideChat');
  const [logView, setLogView] = useState<LogView>('tail');
  const [showAllSteps, setShowAllSteps] = useState(false);
  const stepsId = useId();
  const gateId = run.current_gate?.gate_id ?? run.queued_gate_id;
  const panelOpen = props.gateVisible || code;
  useLayoutEffect(() => { setLarge(false); }, [gateId]);
  const nativeScreen = useRef(false);
  function toggleScreen() {
    if (large) { setLarge(false); return; }
    position.current = feed.current?.scrollTop ?? 0;
    setLarge(true);
    // Keep Ant overlays in the fullscreen tree, including drawers mounted under body.
    if (!document.fullscreenElement && document.fullscreenEnabled) {
      nativeScreen.current = true;
      void document.documentElement.requestFullscreen().catch(() => { nativeScreen.current = false; });
    }
  }
  const { feed, column } = useSimpleFeed(active && !large, props.chat?.feed);
  useLayoutEffect(() => {
    if (panelOpen && gate && feed.current) feed.current.scrollTop = 0;
  }, [panelOpen, gate, feed]);
  const position = useRef(0);
  const expand = useRef<HTMLButtonElement>(null);
  useLayoutEffect(() => {
    if (!large) return;
    if (!active || !gate || !panelOpen) { setLarge(false); return; }
    const exit = () => setLarge(false);
    const key = (e: KeyboardEvent) => { if (e.key === 'Escape' && !e.defaultPrevented) exit(); };
    const nativeExit = () => { if (!document.fullscreenElement && nativeScreen.current) exit(); };
    document.addEventListener('fullscreenchange', nativeExit);
    window.addEventListener('keydown', key);
    const panel = feed.current;
    if (panel) panel.scrollTop = 0;
    const trigger = expand.current;
    return () => {
      window.removeEventListener('keydown', key);
      document.removeEventListener('fullscreenchange', nativeExit);
      if (nativeScreen.current && document.fullscreenElement === document.documentElement) {
        void document.exitFullscreen().catch(() => {});
      }
      nativeScreen.current = false;
      if (panel) panel.scrollTop = position.current;
      trigger?.focus({ preventScroll: true });
    };
  }, [large, active, gate, panelOpen, feed]);
  const status = run.status || '';
  const current = props.nodesStale ? undefined : nodes.filter(n => n.current_line !== false && n.node_id === run.current_node_id)
    .sort((a, b) => (b.attempt_no ?? 0) - (a.attempt_no ?? 0))[0];
  const done = doneSteps(run, nodes);
  const earlierCount = Math.max(0, done.length - RECENT_STEPS);
  const firstStep = showAllSteps ? 0 : earlierCount;
  const results = done.length > 0 && <>
    {earlierCount > 0 && <Button type="text" size="small" className="simple-steps-toggle" data-testid="simple-toggle-steps"
      aria-controls={stepsId} aria-expanded={showAllSteps} onClick={() => setShowAllSteps(value => !value)}
      icon={showAllSteps ? <UpOutlined aria-hidden="true" /> : <DownOutlined aria-hidden="true" />}>
      {showAllSteps ? t('simpleRun.collapseSteps') : t('simpleRun.earlierSteps', { number: earlierCount })}
    </Button>}
    <ul className="simple-done" id={stepsId} data-testid="simple-done">
      {done.slice(firstStep).map((action, i) =>
        <li key={firstStep + i}><CheckCircleFilled className="simple-good" />{action}</li>)}
    </ul>
  </>;
  const failure = ['failed', 'crashed', 'publish_failed'].includes(status);
  const showPublication = ['waiting_publish', 'awaiting_merge', 'completed', 'publish_failed'].includes(status);
  const local = status === 'completed' && run.publish_mode === 'local';
  const step = nodeTitle(run, run.current_gate?.node_id || run.current_node_id);
  const takeover = status === 'human_takeover';
  const gateKind = run.current_gate?.gate_kind;
  const queueLabel = t('simpleRun.queue.' + String(run.queued_reason), { defaultValue: t('simpleRun.queue.unknown') });
  const gateLabel = status === 'queued' ? queueLabel : t(takeover ? 'simpleRun.takeover'
    : gateKind === 'human_input' ? 'simpleRun.input' : gateKind === 'ai_clarification' ? 'simpleRun.clarify'
      : 'simpleRun.approval');
  const title = gate ? step || t('runConsole.currentGate')
    : status === 'running' ? step || t('simpleRun.running') : local ? t('simpleRun.local')
    : t('simpleRun.states.' + status, { defaultValue: formatStatusLabel(status) });
  const completed = status === 'completed';
  const canShowCode = !run.cleared_at && (showPublication || takeover || props.editorAvailable);
  const tone = gate ? 'gate' : completed ? 'success' : status === 'cancelled' ? 'neutral' : 'active';
  const gateButtons = gate && <div className="simple-row simple-gate-actions">
    {!large && <Button data-testid="simple-toggle-gate" type={props.gateVisible ? 'default' : 'primary'}
      aria-expanded={props.gateVisible} onClick={props.toggleGate}>
      {t(props.gateVisible ? 'simpleRun.closeGate' : 'simpleRun.openGate')}
    </Button>}
    {canShowCode && !large && <Button icon={<CodeOutlined />} onClick={toggleCode} aria-expanded={code}>
      {t(code ? 'simpleRun.fold' : 'simpleRun.changes')}
    </Button>}
    {panelOpen && <Button ref={expand} type="text" data-testid="simple-fullscreen"
      icon={large ? <CompressOutlined /> : <ExpandOutlined />} onClick={toggleScreen}>
      {t(large ? 'simpleRun.exit' : 'simpleRun.full')}
    </Button>}
  </div>;
  return <div hidden={!active} ref={layout.root}
    className={'simple-run' + (panelOpen ? ' is-wide' : '') + (large ? ' is-large' : '')
      + (split ? ' is-split' : '') + (layout.hidden ? ' chat-hidden' : '')}
    data-testid="simple-run"
    style={{ gridTemplateColumns: split ? layout.columns : undefined, '--form-width': layout.centeredWidth,
      '--paper': token.colorBgContainer, '--soft': token.colorFillQuaternary, '--edge': token.colorBorderSecondary,
      '--ink': token.colorText, '--dim': token.colorTextSecondary, '--good': token.colorSuccess,
      '--bad': token.colorError, '--info': token.colorInfo, '--warn': token.colorWarning } as React.CSSProperties}>
    <div hidden={large} className="simple-pin">
      <Task run={run} project={project}>
        {props.chat && <Button type="text" size="small" data-testid="simple-toggle-chat"
          aria-label={toggleLabel} title={toggleLabel} aria-expanded={!layout.hidden}
          aria-controls={chatId} icon={<CommentOutlined />} onClick={layout.toggle}>
          <span className="simple-chat-label">{toggleLabel}</span>
        </Button>}
      </Task>
    </div>
    <div className="simple-feed" id={statusId} ref={feed} data-testid="simple-feed">
      <div className="simple-column" ref={column}>
        {staleSince != null && <Alert type="warning" message={t('simpleRun.stale', { time: new Date(staleSince).toLocaleTimeString() })} />}
        {gate && panelOpen ? <div className="simple-row simple-gate-head">
          <SafetyOutlined /><strong>Gate</strong> · {title}
          <div className="simple-spacer" />
          {gateButtons}
        </div> : failure ? <Failure key={props.diagnosis?.execution || run.error_code} {...props} /> : <>
          <section className={'simple-card simple-' + tone} data-testid="simple-summary">
            {(gate || status === 'running' || status === 'queued' || showPublication) && results}
            <div className="simple-row">
              <div className="simple-summary-title">
                <div className="simple-row simple-kicker">
                  {gate ? <SafetyOutlined /> : completed ? <CheckCircleFilled />
                    : status === 'cancelled' ? <StopOutlined /> : <LoadingOutlined />}
                  {gate ? gateLabel : completed ? t('simpleRun.result') : t('simpleRun.progress')}
                  {status === 'running' && current && ' · ' + t('simpleRun.attempt', { number: current.attempt_no })}
                </div>
                <h2>{title}</h2>
                {takeover && <div className="simple-muted">
                  {[run.current_gate?.payload?.takeover_started_by, run.current_gate?.payload?.takeover_mode,
                    run.current_gate?.payload?.takeover_branch || run.work_branch].filter(Boolean).join(' · ')}
                </div>}
              </div>
              {gateButtons}
            </div>
            {!gate && status === 'queued' && <p>{queueLabel}</p>}
            {status === 'cancelled' && run.error_code === 'WORKER_OPERATOR_SHUTDOWN' && run.error_message && <p>{run.error_message}</p>}
            {!gate && staleSince == null && ['running', 'created', 'queued'].includes(status) &&
              <p className="simple-muted">{t(status === 'running' ? 'simpleRun.healthy' : 'simpleRun.wait')}</p>}
            {status === 'running' && current?.node_execution_id && ['running', 'created'].includes(current.status || '') &&
              ['command', 'ai'].includes(current.node_kind?.toLowerCase() || '') &&
              <SimpleLog key={current.node_execution_id} run={run.run_id!} attempt={current.node_execution_id} onDenied={props.onDenied}
                ai={current.node_kind?.toLowerCase() === 'ai'} active={active} view={logView} onViewChange={setLogView} />}
          </section>
          {status === 'waiting_external_gate' && current?.node_execution_id &&
            <ExternalGatePanel onReadError={props.onDenied} visible={active} copyLog runId={run.run_id} nodeExecutionId={current.node_execution_id} active={active} />}
        </>}
        {showPublication && <Publication run={run} active={active} onDenied={props.onDenied} />}
        {!gate && (canShowCode ? <Button icon={<CodeOutlined />} onClick={toggleCode} aria-expanded={code}>
          {t(code ? 'simpleRun.fold' : 'simpleRun.changes')}
        </Button> : completed && run.cleared_at && <p>{t('runConsole.clearedRunHint')}</p>)}
        <div className="simple-workbench" data-testid="simple-workbench" hidden={!panelOpen} ref={active ? attach : undefined} />
        <div hidden={large || layout.hidden || layout.wide} ref={props.chat?.history} className="simple-history" />
      </div>
    </div>
    {split && <div role="separator" aria-orientation="vertical" aria-controls={statusId}
      aria-label={t('simpleRun.resizeChat')} title={t('simpleRun.resizeHint')} tabIndex={0}
      className="simple-divider" data-testid="simple-divider" {...layout.separator} />}
    <div id={chatId} className="simple-chat" hidden={large || layout.hidden}>
      {layout.wide && <div ref={props.chat?.setSideHistory} className="simple-history simple-side-history" />}
      <div ref={props.chat?.dock} className="simple-dock" />
    </div>
  </div>;
}
