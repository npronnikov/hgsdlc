import { Button, Input, Segmented, Select, Tooltip } from 'antd';
import type { TextAreaRef } from 'antd/es/input/TextArea';
import { ArrowUpOutlined, BorderOutlined } from '@ant-design/icons';
import { forwardRef } from 'react';
import { useTranslation } from 'react-i18next';
import type { RepoChatMode, RepoChatModel } from '../model';

export interface RepoChatComposerProps {
  value: string;
  onChange: (value: string) => void;
  onSend: () => void;
  onStop?: () => void;
  /** Режим хода: «План» — только чтение, «Правки» — агент меняет рабочую копию. */
  mode: RepoChatMode;
  onModeChange: (mode: RepoChatMode) => void;
  model: string | undefined;
  onModelChange: (model: string | undefined) => void;
  models: RepoChatModel[];
  streaming?: boolean;
  /** Причина, по которой отправка недоступна; null — можно отправлять. */
  blocker?: string | null;
  busy?: boolean;
}

/** Поле ввода чата: Enter — отправить, Shift+Enter — новая строка; выбор режима и модели. */
export const RepoChatComposer = forwardRef<TextAreaRef, RepoChatComposerProps>(function RepoChatComposer(
  { value, onChange, onSend, onStop, mode, onModeChange, model, onModelChange, models, streaming = false, blocker = null, busy = false },
  ref,
) {
  const { t } = useTranslation();
  const canSend = !streaming && !busy && !blocker && value.trim().length > 0;

  return (
    <div className="repo-chat-composer-wrap">
      <div className="repo-chat-composer">
        <Input.TextArea
          ref={ref}
          variant="borderless"
          className="repo-chat-input"
          autoSize={{ minRows: 2, maxRows: 12 }}
          aria-label={t('repoChat.inputLabel')}
          placeholder={t('repoChat.inputPlaceholder')}
          value={value}
          onChange={(event) => onChange(event.target.value)}
          onKeyDown={(event) => {
            if (event.key !== 'Enter' || event.shiftKey || event.nativeEvent.isComposing) return;
            event.preventDefault();
            if (canSend) onSend();
          }}
        />
        <div className="repo-chat-toolbar">
          <Segmented<RepoChatMode>
            size="small"
            aria-label={t('repoChat.modeLabel')}
            value={mode}
            onChange={onModeChange}
            options={(['plan', 'edit'] as const).map((item) => ({
              value: item,
              label: (
                <Tooltip title={t(`repoChat.modes.${item}Hint`)}>
                  <span>{t(`repoChat.modes.${item}`)}</span>
                </Tooltip>
              ),
            }))}
          />
          <Select
            variant="borderless"
            size="small"
            className="repo-chat-model-select"
            popupMatchSelectWidth={false}
            aria-label={t('repoChat.model')}
            placeholder={t('repoChat.model')}
            value={model}
            onChange={(next: string | undefined) => onModelChange(next)}
            allowClear
            options={models.map((item) => ({
              value: item.model_id,
              label: item.name || item.model_id,
              title: item.description || undefined,
            }))}
          />
          <span className="repo-chat-toolbar-spacer" />
          {streaming ? (
            <Tooltip title={t('repoChat.stop')}>
              <Button shape="circle" icon={<BorderOutlined />} aria-label={t('repoChat.stop')} onClick={onStop} />
            </Tooltip>
          ) : (
            <Tooltip title={blocker ?? t('repoChat.send')}>
              <Button
                type="primary"
                shape="circle"
                icon={<ArrowUpOutlined />}
                aria-label={t('repoChat.send')}
                loading={busy}
                disabled={!canSend}
                onClick={onSend}
              />
            </Tooltip>
          )}
        </div>
      </div>
      <div className="repo-chat-hint">{blocker && value.trim() ? blocker : t('repoChat.keysHint')}</div>
    </div>
  );
});
