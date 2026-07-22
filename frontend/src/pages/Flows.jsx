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
const TEAM_SCOPE_TOOLTIP = 'This flow has team scope.';

const truncateCardName = (value, max = 26) => {
  if (!value) return '';
  return value.length > max ? `${value.slice(0, max)}...` : value;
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

export default function Flows() {
  const [searchParams, setSearchParams] = useSearchParams();
  const [runtimeCodingAgent, setRuntimeCodingAgent] = useState(null);
  const [runtimeLoaded, setRuntimeLoaded] = useState(false);
  const defaultAgentAppliedRef = useRef(false);
  const initialHasCodingAgentFilterRef = useRef(searchParams.has('codingAgent'));

  const navigate = useNavigate();
  const { user } = useAuth();
  const canManageCatalog = user?.roles?.includes('ADMIN') || user?.roles?.includes('FLOW_CONFIGURATOR');
  const [flows, setFlows] = useState([]);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [nextCursor, setNextCursor] = useState(null);
  const [hasMore, setHasMore] = useState(false);
  const [filters, setFilters] = useState(() => parseFiltersFromSearchParams(searchParams));
  const [deprecateTarget, setDeprecateTarget] = useState(null);
  const [deprecating, setDeprecating] = useState(false);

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

  const loadFlows = async ({ cursor = null, append = false, signal = null } = {}) => {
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

      const data = await apiRequest(`/flows/query?${params.toString()}`, signal ? { signal } : undefined);
      const mapped = (data.items || []).map((flow) => ({
        key: flow.flow_id,
        name: flow.title || flow.flow_id,
        flowId: flow.flow_id,
        description: flow.description || '',
        codingAgent: flow.coding_agent,
        teamCode: flow.team_code,
        scope: flow.scope,
        platformCode: flow.platform_code,
        tags: flow.tags || [],
        flowKind: flow.flow_kind,
        riskLevel: flow.risk_level,
        lifecycleStatus: flow.lifecycle_status,
        nodeCount: flow.node_count,
        status: flow.status,
        version: flow.version,
        canonical: flow.canonical_name,
      }));
      if (append) {
        setFlows((prev) => [...prev, ...mapped]);
      } else {
        setFlows(mapped);
      }
      setNextCursor(data.next_cursor || null);
      setHasMore(Boolean(data.has_more));
    } catch (err) {
      if (err?.name === 'AbortError' || signal?.aborted) {
        return;
      }
      message.errorFrom(err, 'Failed to load flows');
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
      loadFlows({ cursor: null, append: false, signal: controller.signal });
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
    flows.forEach((flow) => {
      const value = normalizeAgent(flow.codingAgent);
      if (value) merged.add(value);
    });
    return Array.from(merged).sort();
  }, [runtimeCodingAgent, flows]);

  const canDeprecate = (flow) => (
    canManageCatalog
    && flow?.status === 'published'
    && (flow?.lifecycleStatus == null || flow?.lifecycleStatus === 'active')
  );
  const canRemoveDraft = (flow) => canManageCatalog && flow?.status === 'draft';

  const removeDraft = async (flow) => {
    try {
      await apiRequest(`/flows/${flow.flowId}/versions/${flow.version}/draft`, { method: 'DELETE' });
      message.success('Draft deleted');
      await loadFlows({ cursor: null, append: false });
    } catch (err) {
      message.errorFrom(err, 'Failed to delete flow draft');
    }
  };

  const openRemoveDraftConfirm = (flow) => {
    Modal.confirm({
      title: 'Remove draft flow?',
      content: `Flow ${flow.flowId}@${flow.version} will be removed.`,
      okText: 'Remove',
      okButtonProps: { danger: true },
      cancelText: 'Cancel',
      onOk: () => removeDraft(flow),
    });
  };

  const buildCardMenu = (flow) => {
    const items = [];
    if (canDeprecate(flow)) {
      items.push({ key: 'deprecate', label: 'Deprecate' });
    }
    if (canRemoveDraft(flow)) {
      items.push({ key: 'remove', label: 'Remove', danger: true });
    }
    return items;
  };

  const requestDeprecation = async () => {
    if (!deprecateTarget) return;
    setDeprecating(true);
    try {
      await apiRequest(`/flows/${deprecateTarget.flowId}/deprecate`, { method: 'POST' });
      message.success('Deprecation request created');
      setDeprecateTarget(null);
      await loadFlows({ cursor: null, append: false });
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
          <div className="skills-header-controls">
            <div className="catalog-toolbar catalog-toolbar-inline">
              <Input
                allowClear
                value={filters.search}
                onChange={(event) => setFilters((prev) => ({ ...prev, search: event.target.value }))}
                placeholder="Search flows"
                prefix={<SearchOutlined />}
                className="catalog-toolbar-search"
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
            <Space>
              {canManageCatalog ? (
                <Button type="primary" icon={<PlusOutlined />} onClick={() => navigate('/flows/create')}>New Flow</Button>
              ) : null}
            </Space>
          </div>
        </div>
      </HeaderActionsPortal>

      <div className="cards-fullscreen">
        {loading ? (
          <div className="card-muted">Loading...</div>
        ) : flows.length === 0 ? (
          <div className="catalog-empty-state">
            <div className="card-muted catalog-empty-state-text">
              No flows found. Press "New Flow" to create a new flow.
            </div>
          </div>
        ) : (
          <div className="cards-grid">
            {flows.map((flow) => {
              const card = (
                <Card
                  key={flow.key}
                  className={`resource-card flow-card status-${(flow.status || 'unknown').toLowerCase()} ${getCatalogScopeCardClass(flow.scope)}`}
                  hoverable
                  onClick={() => navigate(`/flows/${flow.flowId}`)}
                >
                <div className="resource-card-header minimal-card-header">
                  <div className="resource-card-title minimal-card-title">
                    <span className="resource-card-name" title={flow.name}>{truncateCardName(flow.name)}</span>
                    <span className="resource-card-subtitle mono">{flow.flowId}@{flow.version}</span>
                  </div>
                  <div className="resource-card-actions" onClick={(event) => event.stopPropagation()}>
                    <span className="minimal-card-status">{formatStatusLabel(flow.status || 'unknown')}</span>
                    {buildCardMenu(flow).length > 0 ? (
                      <Dropdown
                        trigger={['click']}
                        menu={{
                          items: buildCardMenu(flow),
                          onClick: ({ key, domEvent }) => {
                            domEvent?.stopPropagation?.();
                            if (key === 'deprecate') {
                              setDeprecateTarget(flow);
                            }
                            if (key === 'remove') {
                              openRemoveDraftConfirm(flow);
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
                {flow.description && <Text type="secondary" className="resource-card-description">{flow.description}</Text>}
                <div className="minimal-card-meta-line">
                  <span>{flow.flowKind || 'type: —'}</span>
                  <span>{flow.riskLevel || 'risk: —'}</span>
                  <span>{flow.scope || 'scope: —'}</span>
                  <span>{flow.platformCode || 'platform: —'}</span>
                  <span>nodes: {flow.nodeCount ?? '—'}</span>
                </div>
                {(flow.tags || []).length > 0 && (
                  <div className="resource-tags-row minimal-card-tags-row">
                    {(flow.tags || []).slice(0, 5).map((tag) => (
                      <span key={`${flow.key}-${tag}`} className="resource-tag minimal-card-tag">#{tag}</span>
                    ))}
                  </div>
                )}
                <div className="resource-card-footer minimal-card-footer">
                  <span className="resource-chip minimal-card-chip">{flow.codingAgent || 'no agent'}</span>
                  <span className="minimal-card-footer-item">TEAM: {flow.teamCode || 'no team'}</span>
                </div>
                </Card>
              );
              return flow.scope === 'team' ? (
                <Tooltip key={flow.key} title={TEAM_SCOPE_TOOLTIP}>
                  {card}
                </Tooltip>
              ) : card;
            })}
          </div>
        )}
        {!loading && flows.length > 0 && (
          <div className="skills-list-footer">
            <div className="skills-list-footer-center">
              {hasMore && (
                <Button
                  type="default"
                  onClick={() => loadFlows({ cursor: nextCursor, append: true })}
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
        title="Deprecate flow?"
        open={!!deprecateTarget}
        onCancel={() => setDeprecateTarget(null)}
        onOk={requestDeprecation}
        okText="Deprecate"
        cancelText="Cancel"
        confirmLoading={deprecating}
      >
        <div style={{ display: 'grid', gap: 8 }}>
          <Text>
            A publication request will be created for <span className="mono">{deprecateTarget?.canonical || deprecateTarget?.flowId}</span> with lifecycle_status=deprecated.
          </Text>
          <Text type="secondary">
            {deprecateTarget?.scope === 'team'
              ? 'After approval, deprecation will be finalized in DB without PR.'
              : 'After approval, deprecation will be published via Pull Request to catalog.'}
          </Text>
          <Text type="secondary">
            After publication this flow will be excluded from launch and new selections.
          </Text>
        </div>
      </Modal>
    </div>
  );
}
