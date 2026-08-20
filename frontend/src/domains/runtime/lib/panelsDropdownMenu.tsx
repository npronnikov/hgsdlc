/**
 * Билдер MenuProps для dropdown «Views» (группа «Показать» + toggle видимости
 * панелей). Общий для run-console и flow-debug; DOM/className 1:1 с v1.
 */

import type { ReactNode } from 'react';
import type { MenuProps } from 'antd';
import type { TFunction } from 'i18next';
import { EyeOutlined, EyeInvisibleOutlined } from '@ant-design/icons';

export interface PanelsDropdownMenuArgs {
  panels: ReadonlyArray<{ key: string; labelKey: string }>;
  visiblePanels: ReadonlyArray<string>;
  t: TFunction;
  groupLabelKey: string;
  onToggle: (key: string) => void;
}

export function buildPanelsDropdownMenu({
  panels,
  visiblePanels,
  t,
  groupLabelKey,
  onToggle,
}: PanelsDropdownMenuArgs): MenuProps {
  return {
    className: 'panels-dropdown-menu',
    items: [
      {
        key: 'show',
        type: 'group',
        label: t(groupLabelKey),
        children: panels.map((panel) => {
          const visible = visiblePanels.includes(panel.key);
          return {
            key: panel.key,
            icon: (
              <span className={`flow-debugger-view-menu-icon ${visible ? 'is-visible' : 'is-hidden'}`}>
                {visible ? <EyeOutlined /> : <EyeInvisibleOutlined />}
              </span>
            ) as ReactNode,
            label: (
              <span className={`flow-debugger-view-menu-label ${visible ? 'is-visible' : 'is-hidden'}`}>
                {t(panel.labelKey)}
              </span>
            ) as ReactNode,
          };
        }),
      },
    ],
    onClick: ({ key }: { key: string }) => {
      onToggle(key);
    },
  };
}
