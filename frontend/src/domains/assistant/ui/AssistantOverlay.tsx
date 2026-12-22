import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { Suspense, useContext, useEffect, useLayoutEffect, useState, type PropsWithChildren } from 'react';
import { useLocation, useMatch } from 'react-router-dom';
import { FloatButton, theme } from 'antd';
import { CommentOutlined, LoadingOutlined, RobotOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { lazyWithRetry } from '@shared/lib/lazyWithRetry';
import { useAssistantProposalCapability } from '../hooks/useAssistantProposalEvents';
import { prefetchChatModels, useAssistantProposalEvents } from '../hooks';
import './assistantOverlay.css';
import { ChatMountContext, type Targets } from '../hooks/embeddedChat';

const AssistantWindow = lazyWithRetry(() => import('./AssistantWindow').then((module) => ({ default: module.AssistantWindow })));

// Keep the shell mounted even when the assistant is hidden or access is revoked.
export function AssistantOverlay({ hidden = false, children }: PropsWithChildren<{ hidden?: boolean }>): JSX.Element {
  const [targets, register] = useState<Targets | null>(null);
  const { search } = useLocation();
  const runId = useMatch('/run-console') ? new URLSearchParams(search).get('runId') : null;
  const session = useContext(RunEventSessionContext);
  // A lazy route may not have mounted yet. Never fall back to a floating Run
  // chat (or its independent polling) without a matching, authorised Run.
  const current = runId && targets?.runId === runId && targets.session === session ? targets : null;
  return (
    <>
      <ChatMountContext.Provider value={register}>{children}</ChatMountContext.Provider>
      <Launcher key={session} hidden={hidden || (!!runId && !current?.allowed)}
        targets={current} owner={JSON.stringify([session, runId])} />
    </>
  );
}

function Launcher({ hidden, targets, owner }: { hidden: boolean; targets: Targets | null; owner: string }) {
  const { t } = useTranslation();
  const { token } = theme.useToken();
  const embedded = targets?.embedded;
  const [retained, setRetained] = useState('');
  useLayoutEffect(() => {
    if (hidden) setRetained('');
    else if (embedded) setRetained(owner);
  }, [hidden, embedded, owner]);
  const [open, setOpen] = useState(false);
  const proposalsEnabled = useAssistantProposalCapability();
  useAssistantProposalEvents(proposalsEnabled);
  // Каталог моделей чата прогревается здесь же: к моменту открытия окна селектор
  // модели уже заполнен (и работает до выбора/создания беседы).
  useEffect(() => {
    if (!hidden) void prefetchChatModels();
  }, [hidden]);

  if (hidden) return null;

  return (
    <>
      {!open && !embedded && (
        <FloatButton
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
      {(open || embedded || retained === owner) && (
        <Suspense fallback={<FloatButton icon={<LoadingOutlined />} tooltip={t('common.loading')} />}>
          <AssistantWindow key={owner} targets={targets} hidden={!open && !embedded} onClose={() => setOpen(false)} />
        </Suspense>
      )}
    </>
  );
}
