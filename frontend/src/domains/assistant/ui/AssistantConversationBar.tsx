import { Button, Select, theme } from 'antd';
import { DownOutlined, PlusOutlined } from '@ant-design/icons';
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
  /** A next page of conversations exists on the server (#18). When true (and
   *  onLoadMore provided), a "Load more" footer is appended to the dropdown. */
  hasMore?: boolean;
  loadingMore?: boolean;
  onLoadMore?: () => void;
}

// Chat-mode switcher: Select of conversations + "New chat"; "Load more" footer fetches older pages (#18).
export function AssistantConversationBar({
  conversations,
  activeId,
  loading,
  disabled,
  onSelect,
  onNew,
  hasMore = false,
  loadingMore = false,
  onLoadMore,
}: Props): JSX.Element {
  const { t } = useTranslation();
  const { token } = theme.useToken();

  const options = conversations.map((c) => ({
    value: c.id,
    label: c.title?.trim() || t('assistant.untitled_chat'),
  }));

  const showLoadMore = hasMore && typeof onLoadMore === 'function';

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
          dropdownRender={(menu) => (
            <>
              {menu}
              {showLoadMore && (
                <div
                  data-testid="assistant-load-more-conversations"
                  style={{ padding: 4, borderTop: `1px solid ${token.colorBorderSecondary}` }}
                >
                  <Button
                    type="link"
                    block
                    icon={<DownOutlined />}
                    loading={loadingMore}
                    onClick={() => onLoadMore?.()}
                  >
                    {t('assistant.load_more')}
                  </Button>
                </div>
              )}
            </>
          )}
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
