import { useId, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Alert, Button, theme } from 'antd';
import { Link } from 'react-router-dom';
import { FileTextOutlined, SafetyOutlined, StopOutlined, CodeOutlined, ReloadOutlined, CheckCircleFilled, CloseCircleFilled, DownOutlined, ExpandOutlined, CompressOutlined, UpOutlined, BranchesOutlined, LoadingOutlined } from '@ant-design/icons';
import { publication, CopyOutput, ExternalGatePanel, RunElapsed, usePrStates, type RunLike } from '@domains/runtime/run-detail';
import { resolveRunType, formatDate, displayUserName } from '@domains/runtime/lib';
import { isRunActive } from '@shared/lib/ACTIVE_RUN_STATUSES';
import { formatStatusLabel, useAuth } from '@shared/index';
import type { useDiagnosis } from '../hooks/useSimpleRun';
import { cause, confirmedCause, doneSteps, failureLine, lengthFailure, nodeTitle, type Attempt, type RunAction } from '../model/simpleRun';
import { SimpleLog, type LogView } from './SimpleLog';
import { useSimpleFeed } from '../hooks/useSimpleFeed';
import './simpleRun.css';

const RECENT_STEPS = 5;

interface Props {
  onFullscreenChange?: (fullscreen: boolean) => void;
  active: boolean;
  run: RunLike;
  project: string;
  nodes: Attempt[];
  nodesStale?: boolean;
  diagnosis: ReturnType<typeof useDiagnosis>;
  staleSince?: number;
  gate: boolean;
  gateAllowed?: boolean;
  gateVisible: boolean;
  toggleGate: () => void;
  attach: (el: HTMLDivElement | null) => void;
  code: boolean;
  toggleCode: () => void;
  primary?: RunAction;
  editorAvailable?: boolean;
  onAction: (key: string) => void;
  canOperate: boolean;
  onDenied?: (error: unknown) => void;
}

function WaitingGate({ gate }: { gate: RunLike['current_gate'] }) {
  const { t, i18n } = useTranslation();
  const { roleCatalog } = useAuth();
  const labels = (gate?.waiting_roles ?? []).map(id => {
    const role = roleCatalog?.roles.find(item => item.id === id);
    return role?.approvalLabel ?? role?.label ?? id;
  });
  const roles = new Intl.ListFormat(i18n.language, {
    type: gate?.status === 'review_in_progress' ? 'conjunction' : 'disjunction',
  }).format(labels);
  if (!roles) return null;
  const message = gate?.gate_kind === 'human_input' ? 'simpleRun.inputFrom'
    : gate?.gate_kind === 'ai_clarification' ? 'simpleRun.clarifyFrom' : 'simpleRun.approvalFrom';
  return <span data-testid="simple-gate-waiting">{t(message, { roles })}</span>;
}

function Task({ run, project }: Pick<Props, 'run' | 'project'>) {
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

function Publication({ run, active, onDenied, hidden }: Pick<Props, 'run' | 'active' | 'onDenied'> & { hidden: boolean }) {
  const { t } = useTranslation();
  const { prStates } = usePrStates({ runId: run.run_id, onReadError: onDenied, enabled: active && run.publish_mode === 'pr', repeat: run.status === 'awaiting_merge' });
  return <div data-testid="simple-publication" hidden={hidden}>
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
  const { run, nodes, project, active, gate, code, attach, toggleCode, staleSince, onFullscreenChange } = props;
  const { t } = useTranslation();
  const { token } = theme.useToken();
  const [large, setLarge] = useState(false);
  const [logView, setLogView] = useState<LogView>();
  const [showAllSteps, setShowAllSteps] = useState(false);
  const stepsId = useId();
  const workbenchId = useId();
  const gateId = run.current_gate?.gate_id ?? run.queued_gate_id;
  const completed = run.status === 'completed';
  const panelOpen = props.gateVisible || code;
  const focusedPanel = panelOpen && (gate || completed);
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
  const { feed, column } = useSimpleFeed(active && !focusedPanel);
  useLayoutEffect(() => {
    if (focusedPanel && feed.current) feed.current.scrollTop = 0;
  }, [focusedPanel, feed]);
  const position = useRef(0);
  const expand = useRef<HTMLButtonElement>(null);
  useLayoutEffect(() => {
    if (!large) return;
    if (!active || !focusedPanel) { setLarge(false); return; }
    onFullscreenChange?.(true);
    const exit = () => setLarge(false);
    const key = (e: KeyboardEvent) => { if (e.key === 'Escape' && !e.defaultPrevented) exit(); };
    const nativeExit = () => { if (!document.fullscreenElement && nativeScreen.current) exit(); };
    document.addEventListener('fullscreenchange', nativeExit);
    window.addEventListener('keydown', key);
    const panel = feed.current;
    if (panel) panel.scrollTop = 0;
    const trigger = expand.current;
    return () => {
      onFullscreenChange?.(false);
      window.removeEventListener('keydown', key);
      document.removeEventListener('fullscreenchange', nativeExit);
      if (nativeScreen.current && document.fullscreenElement === document.documentElement) {
        void document.exitFullscreen().catch(() => {});
      }
      nativeScreen.current = false;
      if (panel) panel.scrollTop = position.current;
      trigger?.focus({ preventScroll: true });
    };
  }, [large, active, focusedPanel, feed, onFullscreenChange]);
  const status = run.status || '';
  const current = props.nodesStale ? undefined : nodes.filter(n => n.current_line !== false && n.node_id === run.current_node_id)
    .sort((a, b) => (b.attempt_no ?? 0) - (a.attempt_no ?? 0))[0];
  const agentLog = current?.node_kind?.toLowerCase() === 'ai';
  const defaultLogView = agentLog && !props.canOperate ? 'hidden' : 'tail';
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
  const canShowCode = props.canOperate && !run.cleared_at && (showPublication || takeover || props.editorAvailable);
  const tone = gate ? 'gate' : completed ? 'success' : status === 'cancelled' ? 'neutral' : 'active';
  const blocked = props.gateAllowed === false || run.current_gate?.can_open === false;
  const openGateLabel = gateKind === 'human_approval' ? 'simpleRun.openReview' : 'simpleRun.openGate';
  const codeButton = canShowCode && !large && <Button data-testid="simple-toggle-code"
    icon={code ? <UpOutlined aria-hidden="true" /> : <CodeOutlined aria-hidden="true" />}
    onClick={toggleCode} aria-controls={workbenchId} aria-expanded={code}>
    {t(code ? 'simpleRun.fold' : 'simpleRun.changes')}
  </Button>;
  const panelActions = (!gate || !blocked) && <div className="simple-row">
    {gate && !large && <Button data-testid="simple-toggle-gate" type={props.gateVisible ? 'default' : 'primary'}
      aria-controls={workbenchId} aria-expanded={props.gateVisible} onClick={props.toggleGate}>
      {t(props.gateVisible ? 'simpleRun.closeGate' : openGateLabel)}
    </Button>}
    {codeButton}
    {focusedPanel && <Button ref={expand} type="text" data-testid="simple-fullscreen"
      icon={large ? <CompressOutlined aria-hidden="true" /> : <ExpandOutlined aria-hidden="true" />} onClick={toggleScreen}>
      {t(large ? 'simpleRun.exit' : 'simpleRun.full')}
    </Button>}
  </div>;
  return <div hidden={!active}
    className={'simple-run' + (panelOpen ? ' is-wide' : '') + (large ? ' is-large' : '')}
    data-testid="simple-run"
    style={{
      '--paper': token.colorBgContainer, '--soft': token.colorFillQuaternary, '--edge': token.colorBorderSecondary,
      '--ink': token.colorText, '--dim': token.colorTextSecondary, '--good': token.colorSuccess,
      '--bad': token.colorError, '--info': token.colorInfo, '--warn': token.colorWarning } as React.CSSProperties}>
    <div hidden={large} className="simple-pin">
      <Task run={run} project={project} />
    </div>
    <div className="simple-feed" ref={feed} data-testid="simple-feed">
      <div className="simple-column" ref={column}>
        {staleSince != null && <Alert type="warning" message={t('simpleRun.stale', { time: new Date(staleSince).toLocaleTimeString() })} />}
        {focusedPanel ? <div className="simple-row simple-panel-head">
          {gate ? <><SafetyOutlined /><strong>Gate</strong> · {title}</>
            : <><CodeOutlined /><strong>{t('runConsole.tabCode')}</strong></>}
          <div className="simple-spacer" />
          {panelActions}
        </div> : failure ? <Failure key={props.diagnosis?.execution || run.error_code} {...props} /> : <>
          <section className={'simple-card simple-' + tone} data-testid="simple-summary">
            {(gate || status === 'running' || status === 'queued' || showPublication) && results}
            <div className="simple-row">
              <div className="simple-summary-title">
                <div className="simple-row simple-kicker">
                  {gate ? <SafetyOutlined /> : completed ? <CheckCircleFilled />
                    : status === 'cancelled' ? <StopOutlined /> : <LoadingOutlined />}
                  {gate && blocked && run.current_gate?.waiting_roles?.length
                    ? <WaitingGate gate={run.current_gate} />
                    : gate ? gateLabel : completed ? t('simpleRun.result') : t('simpleRun.progress')}
                  {status === 'running' && current && ' · ' + t('simpleRun.attempt', { number: current.attempt_no })}
                </div>
                <h2>{title}</h2>
                {takeover && <div className="simple-muted">
                  {[run.current_gate?.payload?.takeover_started_by, run.current_gate?.payload?.takeover_mode,
                    run.current_gate?.payload?.takeover_branch || run.work_branch].filter(Boolean).join(' · ')}
                </div>}
              </div>
              {gate && panelActions}
            </div>
            {!gate && status === 'queued' && <p>{queueLabel}</p>}
            {status === 'cancelled' && run.error_code === 'WORKER_OPERATOR_SHUTDOWN' && run.error_message && <p>{run.error_message}</p>}
            {!gate && staleSince == null && ['running', 'created', 'queued'].includes(status) &&
              <p className="simple-muted">{t(status === 'running' ? 'simpleRun.healthy' : 'simpleRun.wait')}</p>}
            {status === 'running' && current?.node_execution_id && ['running', 'created'].includes(current.status || '') &&
              ['command', 'ai'].includes(current.node_kind?.toLowerCase() || '') &&
              <SimpleLog key={current.node_execution_id} run={run.run_id!} attempt={current.node_execution_id} onDenied={props.onDenied}
                ai={agentLog} active={active} view={logView ?? defaultLogView} onViewChange={setLogView} />}
          </section>
          {status === 'waiting_external_gate' && current?.node_execution_id &&
            <ExternalGatePanel canOperate={props.canOperate} onReadError={props.onDenied} visible={active} copyLog runId={run.run_id} nodeExecutionId={current.node_execution_id} active={active} />}
        </>}
        {showPublication && <Publication run={run} active={active} onDenied={props.onDenied} hidden={focusedPanel} />}
        {!gate && !focusedPanel && codeButton}
        {completed && run.cleared_at && <p>{t('runConsole.clearedRunHint')}</p>}
        <div id={workbenchId} className="simple-workbench" data-testid="simple-workbench" hidden={!panelOpen} ref={active ? attach : undefined} />
      </div>
    </div>
  </div>;
}
