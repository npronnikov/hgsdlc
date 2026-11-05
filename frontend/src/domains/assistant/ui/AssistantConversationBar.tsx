import { useState } from 'react';
import { Button, Input, Modal, Select, Space, theme } from 'antd';
import type { DefaultOptionType } from 'antd/es/select';
import { DownOutlined, EditOutlined, PlusOutlined, RobotOutlined, SafetyOutlined, SwapOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { ErrorSummary, TESTIDS, type ServerFeedback } from '@shared/index';
import type { ConversationKind, ConversationSummary } from '../model';
import type { AssistantScope, GateRow } from '../hooks';

interface Props {
  conversations: ConversationSummary[];
  /** null, когда выбрана гейт-строка (rename/new действуют только на чаты). */
  activeId: string | null;
  loading: boolean;
  disabled: boolean;
  onSelect: (id: string) => void;
  onNew: () => void;
  /** Rename affordance (ASSISTANT conversations only). Omit to hide the control. */
  onRename?: (id: string, title: string) => Promise<boolean>;
  /** Персистентная обратная связь отказа rename: server reason в модалке вместо generic. */
  renameFeedback?: ServerFeedback;
  /** A next page of conversations exists on the server (#18). When true (and
   *  onLoadMore provided), a "Load more" footer is appended to the dropdown. */
  hasMore?: boolean;
  loadingMore?: boolean;
  onLoadMore?: () => void;
  /** Строки группы «Гейты рана» (run-страницы). */
  gateRows?: GateRow[];
  activeGateId?: string | null;
  onSelectGate?: (gateId: string) => void;
  scope: AssistantScope;
  onScopeChange: (scope: AssistantScope) => void;
}

interface ConvoOption {
  value: string;
  label: string;
  kind: ConversationKind;
  // Index sig lets this satisfy antd's BaseOptionType constraint (Select options).
  [key: string]: unknown;
}

const GATE_ROW_PREFIX = 'gate:';

// Chat-mode switcher: grouped Select («Чаты» + «Гейты рана» на run-страницах) +
// "New chat"; footer carries "Load more" (#18) and the scope toggle. Each item
// is prefixed with a kind icon (ASSISTANT: robot, GATE: shield); rename/new act
// only on ASSISTANT rows — гейт-строки read-only.
export function AssistantConversationBar({
  conversations,
  activeId,
  loading,
  disabled,
  onSelect,
  onNew,
  onRename,
  renameFeedback,
  hasMore = false,
  loadingMore = false,
  onLoadMore,
  gateRows = [],
  activeGateId = null,
  onSelectGate,
  scope,
  onScopeChange,
}: Props): JSX.Element {
  const { t } = useTranslation();
  const { token } = theme.useToken();

  const [renameOpen, setRenameOpen] = useState(false);
  const [renameValue, setRenameValue] = useState('');
  const [renameBusy, setRenameBusy] = useState(false);
  const [renameError, setRenameError] = useState<string | null>(null);

  const chatOptions: ConvoOption[] = conversations.map((c) => ({
    value: c.id,
    label: c.title?.trim() || t('assistant.untitled_chat'),
    kind: c.kind,
  }));
  const gateOptions: ConvoOption[] = gateRows.map((g) => ({
    value: `${GATE_ROW_PREFIX}${g.gateId}`,
    label: g.label,
    kind: 'GATE',
  }));
  // antd groups: leaves carry label/kind for search + render; a flat index backs labelRender.
  const leaves = [...chatOptions, ...gateOptions];
  const groupedOptions: DefaultOptionType[] = [
    ...(chatOptions.length > 0 ? [{ label: t('assistant.chat_group'), options: chatOptions }] : []),
    ...(gateOptions.length > 0 ? [{ label: t('assistant.run_gates'), options: gateOptions }] : []),
  ];

  const activeValue = activeGateId ? `${GATE_ROW_PREFIX}${activeGateId}` : activeId ?? undefined;
  const activeConv = conversations.find((c) => c.id === activeId) ?? null;
  // Гейт-строки не переименовываются: activeId=null пока выбрана гейт-строка.
  const canRename = !!activeConv && activeConv.kind === 'ASSISTANT' && !!onRename;

  const renderKindIcon = (kind: ConversationKind) => {
    const color = kind === 'GATE' ? token.colorTextTertiary : token.colorPrimary;
    return kind === 'GATE'
      ? <SafetyOutlined style={{ color }} />
      : <RobotOutlined style={{ color }} />;
  };

  const showLoadMore = hasMore && typeof onLoadMore === 'function';

  const openRename = () => {
    if (!activeConv) return;
    setRenameValue(activeConv.title ?? '');
    setRenameError(null);
    renameFeedback?.clear();
    setRenameOpen(true);
  };

  const closeRename = () => {
    setRenameOpen(false);
    renameFeedback?.clear();
  };

  const submitRename = async () => {
    if (!activeConv || !onRename) return;
    const trimmed = renameValue.trim();
    if (!trimmed) return;
    setRenameBusy(true);
    setRenameError(null);
    const ok = await onRename(activeConv.id, trimmed);
    setRenameBusy(false);
    if (ok) {
      setRenameOpen(false);
    } else if (!renameFeedback) {
      // Фолбэк только для вызывающих без shared feedback: причина сервера
      // иначе теряется; с renameFeedback её показывает ErrorSummary.
      setRenameError(t('assistant.rename_error'));
    }
  };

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
          value={activeValue}
          onChange={(value) => {
            const v = String(value);
            if (v.startsWith(GATE_ROW_PREFIX)) onSelectGate?.(v.slice(GATE_ROW_PREFIX.length));
            else onSelect(v);
          }}
          placeholder={t('assistant.select_conversation')}
          // List refetch must not lock the selector: the footer scope toggle
          // lives inside the same dropdown (loading only shows the spinner).
          disabled={disabled}
          loading={loading}
          optionFilterProp="label"
          notFoundContent={
            loading
              ? t('common.loading')
              : scope === 'context'
                ? (
                  <div>
                    <div>{t('assistant.no_context_conversations')}</div>
                    <div style={{ fontSize: token.fontSizeSM, color: token.colorTextTertiary }}>
                      {t('assistant.no_context_hint')}
                    </div>
                  </div>
                )
                : t('assistant.no_conversations')
          }
          options={groupedOptions}
          optionRender={(opt) => (
            <Space size={6}>
              {renderKindIcon((opt.data?.kind as ConversationKind) ?? 'ASSISTANT')}
              <span>{opt.label}</span>
            </Space>
          )}
          labelRender={(props) => {
            // labelRender gets only {label,value}; resolve kind from the flat leaf index.
            const matched = leaves.find((o) => o.value === String(props.value));
            const kind = matched?.kind ?? 'ASSISTANT';
            return (
              <Space size={6}>
                {renderKindIcon(kind)}
                <span>{props.label}</span>
              </Space>
            );
          }}
          style={{ flex: 1, minWidth: 0 }}
          dropdownRender={(menu) => (
            <>
              {menu}
              <div
                style={{ borderTop: `1px solid ${token.colorBorderSecondary}`, padding: 4 }}
              >
                {showLoadMore && (
                  <div data-testid="assistant-load-more-conversations">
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
                <Button
                  type="link"
                  block
                  data-testid={TESTIDS.assistant.scopeToggle}
                  icon={<SwapOutlined />}
                  onClick={() => onScopeChange(scope === 'context' ? 'all' : 'context')}
                >
                  {t(scope === 'context' ? 'assistant.show_all_chats' : 'assistant.context_chats')}
                </Button>
              </div>
            </>
          )}
        />
        {canRename && (
          <Button
            data-testid={TESTIDS.assistant.rename}
            icon={<EditOutlined />}
            onClick={openRename}
            disabled={disabled}
            aria-label={t('assistant.rename')}
            title={t('assistant.rename')}
          />
        )}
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

      <Modal
        open={renameOpen}
        title={t('assistant.rename_title')}
        okText={t('common.save')}
        cancelText={t('common.cancel')}
        okButtonProps={{ loading: renameBusy, disabled: renameValue.trim().length === 0 }}
        onCancel={closeRename}
        onOk={submitRename}
        destroyOnClose
        maskClosable={!renameBusy}
      >
        <Input
          data-testid={TESTIDS.assistant.renameInput}
          value={renameValue}
          onChange={(e) => {
            // правка заголовка снимает stale-диагностику поля (черновик цел)
            renameFeedback?.onFieldEdit('title');
            setRenameValue(e.target.value);
          }}
          placeholder={t('assistant.rename_placeholder')}
          maxLength={120}
          onPressEnter={submitRename}
          disabled={renameBusy}
          status={renameFeedback?.fieldErrors.title?.length ? 'error' : undefined}
        />
        {renameFeedback?.fieldErrors.title?.length ? (
          <div style={{ marginTop: 4, fontSize: token.fontSizeSM, color: token.colorError }}>
            {renameFeedback.fieldErrors.title[0]}
          </div>
        ) : null}
        {renameFeedback && (
          <ErrorSummary
            error={renameFeedback.summaryError}
            fallback={t('assistant.rename_error')}
            style={{ marginTop: 8 }}
          />
        )}
        {!renameFeedback && renameError && (
          <div style={{ marginTop: 8, fontSize: token.fontSizeSM, color: token.colorError }}>
            {renameError}
          </div>
        )}
      </Modal>
    </div>
  );
}
