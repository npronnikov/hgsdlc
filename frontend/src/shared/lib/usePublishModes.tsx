import { createElement, useEffect, useState, type ReactNode } from 'react';
import { Tooltip } from 'antd';
import { apiRequest } from '@shared/api/request';

/**
 * Перенос frontend/src/hooks/usePublishModes.js. 4 потребителя v1:
 * RunLaunch, FlowDebugger, ProductPipelineMvp, SubagentEditor. Контракт 1:1.
 *
 * NB: импортирует apiRequest напрямую. Для shared-хука это допустимо: он не принадлежит
 * домену, а оркестрирует произвольный GET /settings/publish-modes (configuration
 * платформы). Машинная граница (ui → api) действует на доменных модулях, не на shared.
 */

export const DISABLED_PUBLISH_MODE_TOOLTIP = 'Недоступно в текущем режиме';
export const PR_PUBLISH_MODE_TOOLTIP = 'Необходимо в Git Settings настроить API base URL и API token';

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

function getDisabledTooltip(value: string | undefined): string {
  return value === 'pr' ? PR_PUBLISH_MODE_TOOLTIP : DISABLED_PUBLISH_MODE_TOOLTIP;
}

function PublishModeOptionLabel({ value, label, enabled }: PublishModeOption): ReactNode {
  if (enabled) {
    return label;
  }
  const tooltip = getDisabledTooltip(value);
  return createElement(
    'span',
    { className: 'publish-mode-option-label publish-mode-option-label--disabled' },
    createElement('span', { className: 'publish-mode-option-label__text' }, label),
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

export function usePublishModes(context: string): PublishModeOption[] {
  const [publishModeOptions, setPublishModeOptions] = useState<PublishModeOption[]>([]);

  useEffect(() => {
    let active = true;
    setPublishModeOptions([]);

    const loadPublishModes = async (): Promise<void> => {
      try {
        const response = await apiRequest<{ options?: unknown }>(
          `/settings/publish-modes?context=${encodeURIComponent(context || '')}`,
        );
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
  }, [context]);

  return publishModeOptions;
}
