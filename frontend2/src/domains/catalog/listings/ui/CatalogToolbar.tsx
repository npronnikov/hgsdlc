/**
 * CatalogToolbar — общий тулбар листинга (search + status + agent + new-button).
 * Порт дословный из JSX-блоков HeaderActionsPortal в {Flows,Skills,Subagents}.jsx.
 *
 * Параметризация CatalogResourceKind:
 *   - placeholder = `Search ${kind}` (Search flows/skills/subagents);
 *   - new-button label = `New Flow` | `New Skill` | `New Subagent`;
 *   - navigate URL = `/${kind}/create`;
 *   - data-testid="catalog-rule-search" — ТОЛЬКО subagents (как в source);
 *   - у subagents в <Space> добавлен className="catalog-toolbar-actions" (см. Subagents.jsx:286).
 *
 * Каноничные классы: page-header/page-header-controls, {skills|subagents}-header-controls,
 * catalog-toolbar catalog-toolbar-inline, catalog-toolbar-search, catalog-toolbar-select.
 */

import { Button, Input, Select, Space } from 'antd';
import type { CSSProperties } from 'react';
import { PlusOutlined, SearchOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { HeaderActionsPortal } from '@app/shell';
import { formatStatusLabel } from '@shared/index';
import { STATUS_OPTIONS } from '../model/listingState';
import type { CatalogFilters, CatalogResourceKind } from '../model/types';

const KIND_HEADER_CONTROLS_CLASS: Record<CatalogResourceKind, string> = {
  flows: 'skills-header-controls',
  skills: 'skills-header-controls',
  subagents: 'subagents-header-controls',
};

const KIND_SEARCH_PLACEHOLDER: Record<CatalogResourceKind, string> = {
  flows: 'Search flows',
  skills: 'Search skills',
  subagents: 'Search subagents',
};

const KIND_NEW_LABEL: Record<CatalogResourceKind, string> = {
  flows: 'New Flow',
  skills: 'New Skill',
  subagents: 'New Subagent',
};

export interface CatalogToolbarProps {
  kind: CatalogResourceKind;
  filters: CatalogFilters;
  onFiltersChange: (next: CatalogFilters | ((prev: CatalogFilters) => CatalogFilters)) => void;
  codingAgents: string[];
  canManageCatalog: boolean;
  /** Условие для пустого состояния (используется только страницей — здесь не нужно). */
  emptyStateHint?: string;
}

export function CatalogToolbar(props: CatalogToolbarProps): JSX.Element {
  const { kind, filters, onFiltersChange, codingAgents, canManageCatalog } = props;
  const navigate = useNavigate();
  const statuses = STATUS_OPTIONS;
  const searchTestId = kind === 'subagents' ? 'catalog-rule-search' : undefined;
  const actionsSpaceStyle: CSSProperties | undefined = kind === 'subagents' ? undefined : undefined;
  const actionsSpaceClassName = kind === 'subagents' ? 'catalog-toolbar-actions' : undefined;

  return (
    <HeaderActionsPortal>
      <div className="page-header page-header-controls">
        <div className={KIND_HEADER_CONTROLS_CLASS[kind]}>
          <div className="catalog-toolbar catalog-toolbar-inline">
            <Input
              allowClear
              value={filters.search}
              onChange={(event) => onFiltersChange((prev) => ({ ...prev, search: event.target.value }))}
              placeholder={KIND_SEARCH_PLACEHOLDER[kind]}
              prefix={<SearchOutlined />}
              className="catalog-toolbar-search"
              {...(searchTestId ? { 'data-testid': searchTestId } : {})}
            />
            <Select
              allowClear
              value={filters.status}
              onChange={(value) => onFiltersChange((prev) => ({ ...prev, status: value || null }))}
              options={statuses.map((value) => ({ value, label: formatStatusLabel(value) }))}
              placeholder="Status"
              className="catalog-toolbar-select"
            />
            <Select
              allowClear
              value={filters.codingAgent}
              onChange={(value) => onFiltersChange((prev) => ({ ...prev, codingAgent: value || null }))}
              options={codingAgents.map((value) => ({ value, label: value }))}
              placeholder="Agent"
              className="catalog-toolbar-select"
            />
          </div>
          <Space className={actionsSpaceClassName} style={actionsSpaceStyle}>
            {canManageCatalog ? (
              <Button type="primary" icon={<PlusOutlined />} onClick={() => navigate(`/${kind}/create`)}>
                {KIND_NEW_LABEL[kind]}
              </Button>
            ) : null}
          </Space>
        </div>
      </div>
    </HeaderActionsPortal>
  );
}
