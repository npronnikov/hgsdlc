/**
 * SubagentVersionDropdown — тонкая обёртка над CatalogVersionDropdown для subagent.
 *
 * Сохраняет исходный контракт (consumers не править). Реальный рендер — в generic-компоненте.
 */

import { CatalogVersionDropdown, type CatalogVersionDropdownProps } from './CatalogVersionDropdown';
import type { CatalogVersionEntry } from '../model/types';

export interface SubagentVersionDropdownProps {
  value: string;
  versionOptions: CatalogVersionEntry[];
  disabled: boolean;
  onChange: (value: string) => void;
  placeholder?: string;
  className?: string;
}

export function SubagentVersionDropdown(props: SubagentVersionDropdownProps): JSX.Element {
  const catalogProps: CatalogVersionDropdownProps = {
    kind: 'subagent',
    ...props,
  };
  return <CatalogVersionDropdown {...catalogProps} />;
}
