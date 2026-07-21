/**
 * SkillVersionDropdown — тонкая обёртка над CatalogVersionDropdown для skill.
 *
 * Сохраняет исходный контракт (consumers не править). Реальный рендер — в generic-компоненте.
 */

import { CatalogVersionDropdown, type CatalogVersionDropdownProps } from './CatalogVersionDropdown';
import type { CatalogVersionEntry } from '../model/types';

export interface SkillVersionDropdownProps {
  value: string;
  versionOptions: CatalogVersionEntry[];
  disabled: boolean;
  onChange: (value: string) => void;
  placeholder?: string;
  className?: string;
}

export function SkillVersionDropdown(props: SkillVersionDropdownProps): JSX.Element {
  const catalogProps: CatalogVersionDropdownProps = {
    kind: 'skill',
    ...props,
  };
  return <CatalogVersionDropdown {...catalogProps} />;
}
