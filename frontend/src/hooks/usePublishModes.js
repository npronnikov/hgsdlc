import { createElement, useEffect, useState } from 'react';
import { Tooltip } from 'antd';
import { apiRequest } from '../api/request.js';

export const DISABLED_PUBLISH_MODE_TOOLTIP = 'Недоступно в текущем режиме';
export const PR_PUBLISH_MODE_TOOLTIP = 'Необходимо в Git Settings настроить API base URL и API token';

function normalizePublishModeOptions(options) {
  if (!Array.isArray(options)) {
    return [];
  }
  const normalized = options
    .map((item) => ({
      value: item?.code ?? item?.value,
      label: item?.label ?? item?.name,
      enabled: item?.enabled !== false,
    }))
    .filter((item) => item.value && item.label);
  return normalized;
}

function getDisabledTooltip(value) {
  return value === 'pr' ? PR_PUBLISH_MODE_TOOLTIP : DISABLED_PUBLISH_MODE_TOOLTIP;
}

function PublishModeOptionLabel({ value, label, enabled }) {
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
        '!'
      )
    )
  );
}

export function toPublishModeSelectOptions(options) {
  return (Array.isArray(options) ? options : []).map((option) => ({
    value: option.value,
    label: createElement(PublishModeOptionLabel, option),
    disabled: option.enabled === false,
  }));
}

export function getFirstEnabledPublishMode(options) {
  const list = Array.isArray(options) ? options : [];
  return list.find((item) => item.enabled !== false)?.value || null;
}

export function usePublishModes(context, projectId) {
  const [publishModeOptions, setPublishModeOptions] = useState([]);

  useEffect(() => {
    let active = true;
    setPublishModeOptions([]);

    const loadPublishModes = async () => {
      try {
        const projectQuery = projectId ? `&project_id=${encodeURIComponent(projectId)}` : '';
        const response = await apiRequest(
          `/settings/publish-modes?context=${encodeURIComponent(context || '')}${projectQuery}`
        );
        if (!active) {
          return;
        }
        setPublishModeOptions(normalizePublishModeOptions(response?.options));
      } catch (_) {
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
