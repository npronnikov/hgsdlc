import { useState } from 'react';
import { FloatButton } from 'antd';
import { MessageOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { AssistantWindow } from './AssistantWindow';

// Global launcher → resizable window; mounted once as a sibling of <AppShell/> inside <RequireAuth/>.
export function AssistantOverlay(): JSX.Element {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);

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
