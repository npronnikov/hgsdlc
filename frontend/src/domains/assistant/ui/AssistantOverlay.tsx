import { useEffect, useState } from 'react';
import { FloatButton, theme } from 'antd';
import { CommentOutlined, RobotOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { AssistantWindow } from './AssistantWindow';
import { prefetchChatModels, useAssistantProposalEvents } from '../hooks';
import './assistantOverlay.css';

// Global launcher → resizable window; mounted once as a sibling of <AppShell/> inside <RequireAuth/>.
export function AssistantOverlay({ hidden = false }: { hidden?: boolean }): JSX.Element | null {
  const { t } = useTranslation();
  const { token } = theme.useToken();
  const [open, setOpen] = useState(false);
  // FEAT-1: per-user SSE subscription lives here (not in the window) so proposal
  // events keep flowing — and the Flow Editor keeps previewing — while the chat
  // window is closed.
  useAssistantProposalEvents();
  // Каталог моделей чата прогревается здесь же: к моменту открытия окна селектор
  // модели уже заполнен (и работает до выбора/создания беседы).
  useEffect(() => {
    if (!hidden) void prefetchChatModels();
  }, [hidden]);

  if (hidden) return null;

  return (
    <>
      {!open && (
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
      {open && <AssistantWindow onClose={() => setOpen(false)} />}
    </>
  );
}
