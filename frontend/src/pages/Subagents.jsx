import { useEffect, useMemo, useRef, useState } from 'react';
import { Button, Card, Dropdown, Input, Modal, Select, Space, Tooltip, Typography } from 'antd';
import { message } from '../ui/notifications.js';
import {
  MoreOutlined,
  PlusOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import { useNavigate, useSearchParams } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import { formatStatusLabel } from '../components/StatusTag.jsx';
import { getCatalogScopeCardClass } from '../utils/catalogScope.js';
import {
  appendCatalogScopeParams,
  areCatalogScopesEqual,
  CATALOG_SCOPE_OPTIONS,
  normalizeCatalogScopes,
} from '../utils/catalogScopeFilters.js';
import { useAuth } from '../auth/AuthContext.jsx';
import { apiRequest } from '../api/request.js';

const { Text } = Typography;
const PAGE_LIMIT_DEFAULT = 12;
const DEFAULT_CODING_AGENTS = ['claude', 'qwen', 'gigacode', 'codex', 'opencode'];
const TEAM_SCOPE_TOOLTIP = 'This subagent has team scope.';

const truncateCardName = (value, max = 25) => {
  if (!value) return '';
  return value.length > max ? `${value.slice(0, Math.max(0, max - 3))}...` : value;
};

const normalizeOptional = (value) => {
  const normalized = String(value || '').trim();
  return normalized || null;
};

const normalizeAgent = (value) => {
  const normalized = normalizeOptional(value);
  return normalized ? normalized.toLowerCase() : null;
};

const parseFiltersFromSearchParams = (params) => ({
  search: params.get('search') || '',
  codingAgent: normalizeAgent(params.get('codingAgent')),
  scopes: normalizeCatalogScopes(params.getAll('scope')),
});

const areFiltersEqual = (left, right) => (
  left.search === right.search
  && left.codingAgent === right.codingAgent
  && areCatalogScopesEqual(left.scopes, right.scopes)
);

const buildSearchParams = (filters) => {
  const params = new URLSearchParams();
  if (filters.search.trim()) params.set('search', filters.search.trim());
  if (filters.codingAgent) params.set('codingAgent', filters.codingAgent);
  appendCatalogScopeParams(params, filters.scopes);
  return params;
};

export default function Subagents() {
  const [searchParams, setSearchParams] = useSearchParams();
  const [runtimeCodingAgent, setRuntimeCodingAgent] = useState(null);
  const [runtimeLoaded, setRuntimeLoaded] = useState(false);
  const defaultAgentAppliedRef = useRef(false);
  const initialHasCodingAgentFilterRef = useRef(searchParams.has('codingAgent'));

  const [subagents, setSubagents] = useState([]);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [nextCursor, setNextCursor] = useState(null);
  const [hasMore, setHasMore] = useState(false);
  const [filters, setFilters] = useState(() => parseFiltersFromSearchParams(searchParams));
  const [deprecateTarget, setDeprecateTarget] = useState(null);
  const [deprecating, setDeprecating] = useState(false);
  const navigate = useNavigate();
  const { user } = useAuth();
  const canManageCatalog = user?.roles?.includes('ADMIN') || user?.roles?.includes('FLOW_CONFIGURATOR');

  useEffect(() => {
    const parsedFilters = parseFiltersFromSearchParams(searchParams);
    setFilters((prev) => (areFiltersEqual(prev, parsedFilters) ? prev : parsedFilters));
  }, [searchParams]);

  useEffect(() => {
    const nextParams = buildSearchParams(filters);
    if (nextParams.toString() !== searchParams.toString()) {
      setSearchParams(nextParams, { replace: true });
    }
  }, [filters, searchParams, setSearchParams]);

  useEffect(() => {
    let active = true;
    const loadRuntimeSettings = async () => {
      try {
        const data = await apiRequest('/settings/runtime');
        if (!active) return;
        setRuntimeCodingAgent(normalizeAgent(data?.coding_agent));
      } catch {
        if (!active) return;
        setRuntimeCodingAgent(null);
      } finally {
        if (active) {
          setRuntimeLoaded(true);
        }
      }
    };
    loadRuntimeSettings();
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    if (defaultAgentAppliedRef.current || !runtimeLoaded) {
      return;
    }
    defaultAgentAppliedRef.current = true;
    if (initialHasCodingAgentFilterRef.current || !runtimeCodingAgent) {
      return;
    }
    setFilters((prev) => (prev.codingAgent ? prev : { ...prev, codingAgent: runtimeCodingAgent }));
  }, [runtimeCodingAgent, runtimeLoaded]);

  const loadSubagents = async ({ cursor = null, append = false, signal = null } = {}) => {
    if (append) {
      setLoadingMore(true);
    } else {
      setLoading(true);
    }
    try {
      const params = new URLSearchParams();
      params.set('limit', String(PAGE_LIMIT_DEFAULT));
      if (cursor) params.set('cursor', cursor);
      if (filters.search.trim()) params.set('search', filters.search.trim());
      if (filters.codingAgent) params.set('codingAgent', filters.codingAgent);
      appendCatalogScopeParams(params, filters.scopes);
      params.set('lifecycleStatus', 'active');

      const data = await apiRequest(`/subagents/query?${params.toString()}`, signal ? { signal } : undefined);
      const mapped = (data.items || []).map((subagent) => ({
        key: subagent.subagent_id,
        name: subagent.name || subagent.subagent_id,
        subagentId: subagent.subagent_id,
        description: subagent.description || '',
        codingAgent: subagent.coding_agent,
        teamCode: subagent.team_code,
        scope: subagent.scope,
        platformCode: subagent.platform_code,
        status: subagent.status,
        lifecycleStatus: subagent.lifecycle_status,
        tags: subagent.tags || [],
        version: subagent.version,
        canonical: subagent.canonical_name,
      }));
      if (append) {
        setSubagents((prev) => [...prev, ...mapped]);
      } else {
        setSubagents(mapped);
      }
      setNextCursor(data.next_cursor || null);
      setHasMore(Boolean(data.has_more));
    } catch (err) {
      if (err?.name === 'AbortError' || signal?.aborted) {
        return;
      }
      message.errorFrom(err, 'Failed to load subagents');
    } finally {
      if (!signal?.aborted) {
        if (append) {
          setLoadingMore(false);
        } else {
          setLoading(false);
        }
      }
    }
  };

  useEffect(() => {
    const controller = new AbortController();
    const handle = setTimeout(() => {
      loadSubagents({ cursor: null, append: false, signal: controller.signal });
    }, 250);
    return () => {
      clearTimeout(handle);
      controller.abort();
    };
  }, [
    filters.search,
    filters.codingAgent,
    filters.scopes,
  ]);

  const codingAgents = useMemo(() => {
    const merged = new Set(DEFAULT_CODING_AGENTS);
    if (runtimeCodingAgent) merged.add(runtimeCodingAgent);
    subagents.forEach((subagent) => {
      const value = normalizeAgent(subagent.codingAgent);
      if (value) merged.add(value);
    });
    return Array.from(merged).sort();
  }, [runtimeCodingAgent, subagents]);

  const canDeprecate = (subagent) => (
    canManageCatalog
    && subagent?.status === 'published'
    && (subagent?.lifecycleStatus == null || subagent?.lifecycleStatus === 'active')
  );
  const canRemoveDraft = (subagent) => canManageCatalog && subagent?.status === 'draft';

  const removeDraft = async (subagent) => {
    try {
      await apiRequest(`/subagents/${subagent.subagentId}/versions/${subagent.version}/draft`, { method: 'DELETE' });
      message.success('Draft deleted');
      await loadSubagents({ cursor: null, append: false });
    } catch (err) {
      message.errorFrom(err, 'Failed to delete subagent draft');
    }
  };

  const openRemoveDraftConfirm = (subagent) => {
    Modal.confirm({
      title: 'Remove draft subagent?',
      content: `Subagent ${subagent.subagentId}@${subagent.version} will be removed.`,
      okText: 'Remove',
      okButtonProps: { danger: true },
      cancelText: 'Cancel',
      onOk: () => removeDraft(subagent),
    });
  };

  const buildCardMenu = (subagent) => {
    const items = [];
    if (canDeprecate(subagent)) {
      items.push({ key: 'deprecate', label: 'Deprecate' });
    }
    if (canRemoveDraft(subagent)) {
      items.push({ key: 'remove', label: 'Remove', danger: true });
    }
    return items;
  };

  const requestDeprecation = async () => {
    if (!deprecateTarget) return;
    setDeprecating(true);
    try {
      await apiRequest(`/subagents/${deprecateTarget.subagentId}/deprecate`, { method: 'POST' });
      message.success('Deprecation request created');
      setDeprecateTarget(null);
      await loadSubagents({ cursor: null, append: false });
    } catch (err) {
      message.errorFrom(err, 'Failed to request deprecation');
    } finally {
      setDeprecating(false);
    }
  };

  return (
    <div className="cards-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <div className="subagents-header-controls">
            <div className="catalog-toolbar catalog-toolbar-inline">
              <Input
                allowClear
                value={filters.search}
                onChange={(event) => setFilters((prev) => ({ ...prev, search: event.target.value }))}
                placeholder="Search subagents"
                prefix={<SearchOutlined />}
                className="catalog-toolbar-search"
                data-testid="catalog-rule-search"
              />
              <Select
                mode="multiple"
                value={filters.scopes}
                onChange={(value) => setFilters((prev) => ({ ...prev, scopes: normalizeCatalogScopes(value) }))}
                options={CATALOG_SCOPE_OPTIONS}
                placeholder="Scope"
                aria-label="Scope"
                className="catalog-toolbar-select catalog-scope-filter"
              />
              <Select
                allowClear
                value={filters.codingAgent}
                onChange={(value) => setFilters((prev) => ({ ...prev, codingAgent: value || null }))}
                options={codingAgents.map((value) => ({ value, label: value }))}
                placeholder="Agent"
                className="catalog-toolbar-select"
              />
            </div>
            <Space className="catalog-toolbar-actions">
              {canManageCatalog ? (
                <Button type="primary" icon={<PlusOutlined />} onClick={() => navigate('/subagents/create')}>New Subagent</Button>
              ) : null}
            </Space>
          </div>
        </div>
      </HeaderActionsPortal>

      <div className="cards-fullscreen">
        {loading ? (
          <div className="card-muted">Loading...</div>
        ) : subagents.length === 0 ? (
          <div className="catalog-empty-state">
            <div className="card-muted catalog-empty-state-text">
              No subagents found. Press "New Subagent" to create a new subagent.
            </div>
          </div>
        ) : (
          <div className="cards-grid">
            {subagents.map((subagent) => {
              const card = (
                <Card
                  key={subagent.key}
                  className={`resource-card subagent-card status-${(subagent.status || 'unknown').toLowerCase()} ${getCatalogScopeCardClass(subagent.scope)}`}
                  hoverable
                  onClick={() => navigate(`/subagents/${subagent.subagentId}`)}
                  data-testid={`catalog-rule-card-${subagent.subagentId}`}
                >
                <div className="resource-card-header subagent-card-header">
                  <div className="resource-card-title subagent-card-title">
                    <span className="resource-card-name" title={subagent.name}>{truncateCardName(subagent.name)}</span>
                    <span className="resource-card-subtitle mono">{subagent.subagentId}@{subagent.version}</span>
                  </div>
                  <div className="resource-card-actions" onClick={(event) => event.stopPropagation()}>
                    <span className="subagent-card-status" data-testid={`catalog-rule-status-${subagent.subagentId}`}>{formatStatusLabel(subagent.status || 'unknown')}</span>
                    {buildCardMenu(subagent).length > 0 ? (
                      <Dropdown
                        trigger={['click']}
                        menu={{
                          items: buildCardMenu(subagent),
                          onClick: ({ key, domEvent }) => {
                            domEvent?.stopPropagation?.();
                            if (key === 'deprecate') {
                              setDeprecateTarget(subagent);
                            }
                            if (key === 'remove') {
                              openRemoveDraftConfirm(subagent);
                            }
                          },
                        }}
                      >
                        <Button
                          type="text"
                          size="small"
                          icon={<MoreOutlined />}
                          className="resource-card-menu"
                          onClick={(event) => event.stopPropagation()}
                        />
                      </Dropdown>
                    ) : null}
                  </div>
                </div>
                {subagent.description && <Text type="secondary" className="resource-card-description">{subagent.description}</Text>}
                <div className="subagent-card-meta-line">
                  <span>subagent</span>
                  <span>{subagent.scope || 'scope: —'}</span>
                  <span>{subagent.platformCode || 'platform: —'}</span>
                </div>
                {(subagent.tags || []).length > 0 && (
                  <div className="resource-tags-row subagent-card-tags-row">
                    {(subagent.tags || []).slice(0, 5).map((tag) => (
                      <span key={`${subagent.key}-${tag}`} className="resource-tag subagent-card-tag">#{tag}</span>
                    ))}
                  </div>
                )}
                <div className="resource-card-footer subagent-card-footer">
                  <span className="resource-chip subagent-card-chip">{subagent.codingAgent || 'no agent'}</span>
                  <span className="subagent-card-footer-item">TEAM: {subagent.teamCode || 'no team'}</span>
                </div>
                </Card>
              );
              return subagent.scope === 'team' ? (
                <Tooltip key={subagent.key} title={TEAM_SCOPE_TOOLTIP}>
                  {card}
                </Tooltip>
              ) : card;
            })}
          </div>
        )}
        {!loading && subagents.length > 0 && (
          <div className="subagents-list-footer">
            <div className="subagents-list-footer-center">
              {hasMore && (
                <Button
                  type="default"
                  onClick={() => loadSubagents({ cursor: nextCursor, append: true })}
                  loading={loadingMore}
                  disabled={loadingMore}
                >
                  Load more
                </Button>
              )}
            </div>
          </div>
        )}
      </div>

      <Modal
        title="Deprecate subagent?"
        open={!!deprecateTarget}
        onCancel={() => setDeprecateTarget(null)}
        onOk={requestDeprecation}
        okText="Deprecate"
        cancelText="Cancel"
        confirmLoading={deprecating}
      >
        <div style={{ display: 'grid', gap: 8 }}>
          <Text>
            A publication request will be created for <span className="mono">{deprecateTarget?.canonical || deprecateTarget?.subagentId}</span> with lifecycle_status=deprecated.
          </Text>
          <Text type="secondary">
            {deprecateTarget?.scope === 'team'
              ? 'After approval, deprecation will be finalized in DB without PR.'
              : 'After approval, deprecation will be published via Pull Request to catalog.'}
          </Text>
          <Text type="secondary">
            After publication this subagent will be excluded from new flow selections.
          </Text>
        </div>
      </Modal>
    </div>
  );
}
