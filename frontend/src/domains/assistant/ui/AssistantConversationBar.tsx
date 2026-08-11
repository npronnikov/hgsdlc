import { Button, Select, theme } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import type { ConversationSummary } from '../model';

interface Props {
  conversations: ConversationSummary[];
  activeId: string | null;
  loading: boolean;
  disabled: boolean;
  onSelect: (id: string) => void;
  onNew: () => void;
}

/**
 * LEAN multi-thread switcher: a Select of conversations by title + a "New chat"
 * button. No rename/pin/search/full sidebar. Shown in stub mode only; gate mode
 * keeps the gate-session selectors (AssistantToolbar). The Select picks an
 * existing conversation; the trash button in the header deletes the active one.
 */
export function AssistantConversationBar({
  conversations,
  activeId,
  loading,
  disabled,
  onSelect,
  onNew,
}: Props): JSX.Element {
  const { t } = useTranslation();
  const { token } = theme.useToken();

  const options = conversations.map((c) => ({
    value: c.id,
    label: c.title?.trim() || t('assistant.untitled_chat'),
  }));

  return (
    <div
      style={{
        padding: '8px 12px',
        borderBottom: `1px solid ${token.colorBorderSecondary}`,
      }}
    >
      <div style={{ display: 'flex', gap: 8 }}>
        <Select
          showSearch
          data-testid={TESTIDS.assistant.convoSelect}
          value={activeId ?? undefined}
          onChange={(value) => onSelect(String(value))}
          placeholder={t('assistant.select_conversation')}
          disabled={disabled || loading}
          optionFilterProp="label"
          notFoundContent={
            loading ? t('common.loading') : t('assistant.no_conversations')
          }
          options={options}
          style={{ flex: 1, minWidth: 0 }}
        />
        <Button
          data-testid={TESTIDS.assistant.newChat}
          icon={<PlusOutlined />}
          onClick={onNew}
          disabled={disabled}
          aria-label={t('assistant.new_chat')}
        >
          {t('assistant.new_chat')}
        </Button>
      </div>
    </div>
  );
}
