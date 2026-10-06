import { createElement, useEffect, useState, type ReactNode } from 'react';
import { Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import { apiRequest } from '@shared/api/request';

/**
 * Перенос frontend/src/hooks/usePublishModes.js. 4 потребителя v1:
 * RunLaunch, FlowDebugger, ProductPipelineMvp, SubagentEditor. Контракт 1:1.
 *
 * NB: импортирует apiRequest напрямую. Для shared-хука это допустимо: он не принадлежит
 * домену, а оркестрирует произвольный GET /settings/publish-modes (configuration
 * платформы). Машинная граница (ui → api) действует на доменных модулях, не на shared.
 */

export interface PublishModeOption {
  value: string;
  label: string;
  enabled: boolean;
}

export interface PublishModeSelectOption {
  value: string;
  label: ReactNode;
  disabled: boolean;
}

function normalizePublishModeOptions(options: unknown): PublishModeOption[] {
  if (!Array.isArray(options)) {
    return [];
  }
  return options
    .map((item): Partial<PublishModeOption> => ({
      value: (item as { code?: string; value?: string })?.code ?? (item as { value?: string })?.value,
      label: (item as { label?: string; name?: string })?.label ?? (item as { name?: string })?.name ?? '',
      enabled: (item as { enabled?: boolean })?.enabled !== false,
    }))
    .filter((item): item is PublishModeOption => Boolean(item.value && item.label));
}

function PublishModeOptionLabel({ value, label, enabled }: PublishModeOption): ReactNode {
  const { t } = useTranslation();
  const displayLabel = value === 'local' ? t('publishMode.noPublication') : label;
  if (enabled) {
    return displayLabel;
  }
  const tooltip = value === 'pr' ? t('publishMode.gitSettingsRequired') : t('publishMode.disabledTooltip');
  return createElement(
    'span',
    { className: 'publish-mode-option-label publish-mode-option-label--disabled' },
    createElement('span', { className: 'publish-mode-option-label__text' }, displayLabel),
    createElement(
      Tooltip,
      {
        title: tooltip,
        placement: 'right',
        mouseEnterDelay: 0,
      },
      createElement(
        'span',
        {
          className: 'publish-mode-option-label__badge',
          'aria-label': tooltip,
        },
        '!',
      ),
    ),
  );
}

export function toPublishModeSelectOptions(options: PublishModeOption[]): PublishModeSelectOption[] {
  return (Array.isArray(options) ? options : []).map((option) => ({
    value: option.value,
    label: createElement(PublishModeOptionLabel, option),
    disabled: option.enabled === false,
  }));
}

export function getFirstEnabledPublishMode(options: PublishModeOption[]): string | null {
  const list = Array.isArray(options) ? options : [];
  return list.find((item) => item.enabled !== false)?.value ?? null;
}

export function usePublishModes(context: string, projectId?: string | null): PublishModeOption[] {
  const [publishModeOptions, setPublishModeOptions] = useState<PublishModeOption[]>([]);

  useEffect(() => {
    let active = true;
    setPublishModeOptions([]);

    const loadPublishModes = async (): Promise<void> => {
      try {
        const query = `context=${encodeURIComponent(context || '')}`;
        const scopedQuery = projectId ? `${query}&project_id=${encodeURIComponent(projectId)}` : query;
        const response = await apiRequest<{ options?: unknown }>(`/settings/publish-modes?${scopedQuery}`);
        if (!active) {
          return;
        }
        setPublishModeOptions(normalizePublishModeOptions(response?.options));
      } catch {
        if (!active) {
          return;
        }
        setPublishModeOptions([]);
      }
    };

    loadPublishModes();

    return () => {
      active = false;
    };
  }, [context, projectId]);

  return publishModeOptions;
}
