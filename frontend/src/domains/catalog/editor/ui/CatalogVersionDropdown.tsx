/**
 * CatalogVersionDropdown — generic <Select> выбора версии ресурса каталога.
 *
 * Объединение SkillVersionDropdown и SubagentVersionDropdown:
 *   - skill: метка опции `v{version} · {status}` (formatStatusLabel из shared);
 *   - subagent: метка опции `{version} · {status} · {publicationStatus?}`.
 *
 * Различие управляется пропом `kind` (R9: data-testid/class literals 1:1 сохранены).
 *
 * UI-only.
 */

import { Select } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatStatusLabel } from '@shared/index';
import type { CatalogVersionEntry } from '../model/types';
import type { CatalogResourceKind } from '../hooks/useCatalogEditor';

export interface CatalogVersionDropdownProps {
  kind: CatalogResourceKind;
  value: string;
  versionOptions: CatalogVersionEntry[];
  disabled: boolean;
  onChange: (value: string) => void;
  placeholder?: string;
  className?: string;
}

export function CatalogVersionDropdown(props: CatalogVersionDropdownProps): JSX.Element {
  const {
    kind,
    value,
    versionOptions,
    disabled,
    onChange,
    className = 'rule-version-select',
  } = props;
  const { t } = useTranslation();
  const placeholder = props.placeholder ?? t('catalog.version');
  const options = versionOptions.map((item) => ({
    value: item.value,
    label: kind === 'skill'
      ? `v${item.value} · ${formatStatusLabel(item.status)}`
      : `${item.value} · ${item.status}${item.publicationStatus ? ` · ${item.publicationStatus}` : ''}`,
  }));
  return (
    <Select
      value={value || undefined}
      options={options}
      onChange={onChange}
      className={className}
      placeholder={placeholder}
      disabled={disabled}
    />
  );
}
