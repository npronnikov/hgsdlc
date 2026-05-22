import { useState } from 'react';
import { FloatButton } from 'antd';
import { MessageOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { AssistantWindow } from './AssistantWindow';
import { useAssistantProposalEvents } from '../hooks';

// Global launcher → resizable window; mounted once as a sibling of <AppShell/> inside <RequireAuth/>.
export function AssistantOverlay(): JSX.Element {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  // FEAT-1: per-user SSE subscription lives here (not in the window) so proposal
  // events keep flowing — and the Flow Editor keeps previewing — while the chat
  // window is closed.
  useAssistantProposalEvents();

  return (
    <>
      {!open && (
        <FloatButton
          icon={<MessageOutlined />}
          tooltip={t('assistant.launch')}
          onClick={() => setOpen(true)}
          data-testid={TESTIDS.assistant.launcher}
        />
      )}
      {open && <AssistantWindow onClose={() => setOpen(false)} />}
    </>
  );
}
