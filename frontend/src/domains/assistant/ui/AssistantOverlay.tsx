import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { useContext, useEffect, useId, useLayoutEffect, useRef, useState, type ElementRef, type PropsWithChildren } from 'react';
import { useLocation, useMatch } from 'react-router-dom';
import { Alert, Button, FloatButton, Spin, theme } from 'antd';
import { CommentOutlined, RobotOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { useAssistantProposalCapability } from '../hooks/useAssistantProposalEvents';
import { prefetchChatModels, useAssistantProposalEvents } from '../hooks';
import { DraftSavedContext, useAssistantPage, type AssistantPage } from '../hooks/useAssistantPage';
import { ClosedGateContext, RunAssistantContext, type RunAssistant } from '../hooks/useRunAssistant';
import { forgetUserDrafts } from '../hooks/assistantThreadStore';
import { resetAssistantProposals } from '../model';
import { useAssistantSplit } from '../hooks/useAssistantSplit';
import { AssistantSidebar } from './AssistantSidebar';
import type { AssistantWindowProps } from './AssistantWindow';

// Browsers cache failed module imports by URL. Let Vite emit a distinct
// entry for a manual retry, with the same shared dependencies and base URL.
type ChatModule = typeof import('./AssistantWindow');
const retryImport = import.meta.glob<ChatModule>('./AssistantWindow.tsx', { query: '?retry' })['./AssistantWindow.tsx']!;

// The optional chat must never reload a page with unsaved edits if its chunk is unavailable.
function DeferredAssistant(props: AssistantWindowProps) {
  const { t } = useTranslation();
  const [Chat, setChat] = useState<ChatModule['AssistantWindow']>();
  const [status, setStatus] = useState<'loading' | 'failed' | 'retrying' | 'unavailable'>('loading');
  useEffect(() => {
    if (status !== 'loading' && status !== 'retrying') return;
    let active = true;
    const loading = status === 'loading' ? import('./AssistantWindow') : retryImport();
    void loading.then(
      module => { if (active) setChat(() => module.AssistantWindow); },
      () => { if (active) setStatus(status === 'loading' ? 'failed' : 'unavailable'); },
    );
    return () => { active = false; };
  }, [status]);

  if (Chat) return <Chat {...props} />;
  if (props.hidden) return null;
  const feedback = status === 'failed' || status === 'unavailable'
    ? <Alert type="error" message={t('assistant.loadFailed')}
        action={status === 'failed' && <Button onClick={() => setStatus('retrying')}>{t('common.retry')}</Button>} />
    : <Spin aria-label={t('common.loading')} />;
  return <AssistantSidebar layout={props.layout} controls={props.pageId} onClose={props.onClose}>
    {feedback}
  </AssistantSidebar>;
}

// Keep the page mounted even when the assistant is hidden or access is revoked.
export function AssistantOverlay({ hidden = false, children, username, pageTitle = '' }: PropsWithChildren<{ hidden?: boolean; username?: string; pageTitle?: string }>): JSX.Element {
  const [run, register] = useState<RunAssistant | null>(null);
  const [closedGate, setClosedGate] = useState<string | null>(null);
  const layout = useAssistantSplit(username);
  const pageId = useId();
  const { search } = useLocation();
  const consolePage = useMatch('/run-console');
  const debuggerPage = useMatch('/flow-debug');
  const pipelinePage = useMatch('/product-pipeline');
  const runId = consolePage || debuggerPage || pipelinePage ? new URLSearchParams(search).get('runId') : null;
  const session = useContext(RunEventSessionContext);
  // A lazy route may not have mounted yet. Wait for a matching, authorised Run.
  const current = runId && run?.runId === runId && run.session === session ? run : null;
  const owner = JSON.stringify([username, session]);
  useLayoutEffect(() => () => {
    forgetUserDrafts(owner);
    resetAssistantProposals();
  }, [owner]);
  const { page, onSaved } = useAssistantPage(owner, pageTitle, current?.gateId ?? null, current?.selection);
  return (
    <div className="assistant-workspace">
      <div id={pageId} className="assistant-page">
        <RunAssistantContext.Provider value={register}>
          <ClosedGateContext.Provider value={setClosedGate}>
            <DraftSavedContext.Provider value={onSaved}>{children}</DraftSavedContext.Provider>
          </ClosedGateContext.Provider>
        </RunAssistantContext.Provider>
      </div>
      <Launcher key={owner} hidden={hidden || (!!runId && !current?.allowed)}
        layout={layout} pageId={pageId} page={closedGate && closedGate === page?.gateId ? { ...page, gateClosed: true } : page} />
    </div>
  );
}

function Launcher({ hidden, page, layout, pageId }: {
  hidden: boolean; page: AssistantPage | null; layout: ReturnType<typeof useAssistantSplit>; pageId: string;
}) {
  const { t } = useTranslation();
  const { token } = theme.useToken();
  const launcher = useRef<ElementRef<typeof FloatButton>>(null);
  const context = page?.key ?? '';
  const [open, setOpen] = useState(false);
  const [retained, setRetained] = useState('');
  useLayoutEffect(() => {
    if (hidden || (!open && retained !== context)) setRetained('');
    else if (open) setRetained(context);
  }, [hidden, open, context, retained]);
  const proposalsEnabled = useAssistantProposalCapability();
  useAssistantProposalEvents(proposalsEnabled);
  // Каталог моделей чата прогревается здесь же: к моменту открытия панели селектор
  // модели уже заполнен (и работает до выбора/создания беседы).
  useEffect(() => {
    if (!hidden) void prefetchChatModels();
  }, [hidden]);

  if (hidden || !page) return null;

  return (
    <>
      {!open && (
        <FloatButton
          ref={launcher}
          aria-label={t('assistant.launch')}
          // Крупный робот + маленький «диалог»-бейдж правее-ниже; закрытая
          // кнопка периодически легко трясётся (композит и анимация — в CSS).
          className="assistant-launcher-shake"
          icon={
            <span className="assistant-launcher-icon">
              <RobotOutlined className="assistant-launcher-robot" />
              <CommentOutlined
                className="assistant-launcher-chat"
                style={{
                  background: token.colorPrimary,
                  color: token.colorTextLightSolid,
                  boxShadow: `0 0 0 1.5px ${token.colorBgContainer}`,
                }}
              />
            </span>
          }
          tooltip={t('assistant.launch')}
          onClick={() => setOpen(true)}
          data-testid={TESTIDS.assistant.launcher}
          // Рамка в цвет иконки (токен темы): кнопка различима на любом фоне,
          // включая ховер-состояния antd.
          style={{ border: `1.5px solid ${token.colorPrimary}` }}
        />
      )}
      {(open || retained === context) && (
        <DeferredAssistant key={context} page={page} hidden={!open} layout={layout} pageId={pageId}
          onClose={() => {
            setOpen(false);
            requestAnimationFrame(() => launcher.current?.focus({ preventScroll: true }));
          }} />
      )}
    </>
  );
}
