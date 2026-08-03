import { useState } from 'react';
import { FloatButton } from 'antd';
import { MessageOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { AssistantWindow } from './AssistantWindow';

/**
 * Global floating assistant: a launcher button that expands into a resizable
 * chat window. Mounted once as a sibling of <AppShell/> inside <RequireAuth/>,
 * so it is present on every authenticated page and absent on /login.
 */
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
        />
      )}
      {open && <AssistantWindow onClose={() => setOpen(false)} />}
    </>
  );
}
