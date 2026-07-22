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
const TEAM_SCOPE_TOOLTIP = 'This skill has team scope.';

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

export default function Skills() {
  const [searchParams, setSearchParams] = useSearchParams();
  const [runtimeCodingAgent, setRuntimeCodingAgent] = useState(null);
  const [runtimeLoaded, setRuntimeLoaded] = useState(false);
  const defaultAgentAppliedRef = useRef(false);
  const initialHasCodingAgentFilterRef = useRef(searchParams.has('codingAgent'));

  const [skills, setSkills] = useState([]);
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

  const loadSkills = async ({ cursor = null, append = false, signal = null } = {}) => {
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

      const data = await apiRequest(`/skills/query?${params.toString()}`, signal ? { signal } : undefined);
      const mapped = (data.items || []).map((skill) => ({
        key: skill.skill_id,
        name: skill.name || skill.skill_id,
        skillId: skill.skill_id,
        description: skill.description || '',
        codingAgent: skill.coding_agent,
        teamCode: skill.team_code,
        scope: skill.scope,
        status: skill.status,
        lifecycleStatus: skill.lifecycle_status,
        platformCode: skill.platform_code,
        tags: skill.tags || [],
        skillKind: skill.skill_kind,
        version: skill.version,
        canonical: skill.canonical_name,
      }));
      if (append) {
        setSkills((prev) => [...prev, ...mapped]);
      } else {
        setSkills(mapped);
      }
      setNextCursor(data.next_cursor || null);
      setHasMore(Boolean(data.has_more));
    } catch (err) {
      if (err?.name === 'AbortError' || signal?.aborted) {
        return;
      }
      message.errorFrom(err, 'Failed to load skills');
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
      loadSkills({ cursor: null, append: false, signal: controller.signal });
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
    skills.forEach((skill) => {
      const value = normalizeAgent(skill.codingAgent);
      if (value) merged.add(value);
    });
    return Array.from(merged).sort();
  }, [runtimeCodingAgent, skills]);

  const canDeprecate = (skill) => (
    canManageCatalog
    && skill?.status === 'published'
    && (skill?.lifecycleStatus == null || skill?.lifecycleStatus === 'active')
  );
  const canRemoveDraft = (skill) => canManageCatalog && skill?.status === 'draft';

  const removeDraft = async (skill) => {
    try {
      await apiRequest(`/skills/${skill.skillId}/versions/${skill.version}/draft`, { method: 'DELETE' });
      message.success('Draft deleted');
      await loadSkills({ cursor: null, append: false });
    } catch (err) {
      message.errorFrom(err, 'Failed to delete skill draft');
    }
  };

  const openRemoveDraftConfirm = (skill) => {
    Modal.confirm({
      title: 'Remove draft skill?',
      content: `Skill ${skill.skillId}@${skill.version} will be removed.`,
      okText: 'Remove',
      okButtonProps: { danger: true },
      cancelText: 'Cancel',
      onOk: () => removeDraft(skill),
    });
  };

  const buildCardMenu = (skill) => {
    const items = [];
    if (canDeprecate(skill)) {
      items.push({ key: 'deprecate', label: 'Deprecate' });
    }
    if (canRemoveDraft(skill)) {
      items.push({ key: 'remove', label: 'Remove', danger: true });
    }
    return items;
  };

  const requestDeprecation = async () => {
    if (!deprecateTarget) return;
    setDeprecating(true);
    try {
      await apiRequest(`/skills/${deprecateTarget.skillId}/deprecate`, { method: 'POST' });
      message.success('Deprecation request created');
      setDeprecateTarget(null);
      await loadSkills({ cursor: null, append: false });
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
                placeholder="Search skills"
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
                <Button type="primary" icon={<PlusOutlined />} onClick={() => navigate('/skills/create')}>New Skill</Button>
              ) : null}
            </Space>
          </div>
        </div>
      </HeaderActionsPortal>

      <div className="cards-fullscreen">
        {loading ? (
          <div className="card-muted">Loading...</div>
        ) : skills.length === 0 ? (
          <div className="catalog-empty-state">
            <div className="card-muted catalog-empty-state-text">
              No skills found. Press "New Skill" to create a new skill.
            </div>
          </div>
        ) : (
          <div className="cards-grid">
            {skills.map((skill) => {
              const card = (
                <Card
                  key={skill.key}
                  className={`resource-card skill-card status-${(skill.status || 'unknown').toLowerCase()} ${getCatalogScopeCardClass(skill.scope)}`}
                  hoverable
                  onClick={() => navigate(`/skills/${skill.skillId}`)}
                >
                <div className="resource-card-header skill-card-header">
                  <div className="resource-card-title skill-card-title">
                    <span className="resource-card-name" title={skill.name}>{truncateCardName(skill.name)}</span>
                    <span className="resource-card-subtitle mono">{skill.skillId}@{skill.version}</span>
                  </div>
                  <div className="resource-card-actions" onClick={(event) => event.stopPropagation()}>
                    <span className="skill-card-status">{formatStatusLabel(skill.status || 'unknown')}</span>
                    {buildCardMenu(skill).length > 0 ? (
                      <Dropdown
                        trigger={['click']}
                        menu={{
                          items: buildCardMenu(skill),
                          onClick: ({ key, domEvent }) => {
                            domEvent?.stopPropagation?.();
                            if (key === 'deprecate') {
                              setDeprecateTarget(skill);
                            }
                            if (key === 'remove') {
                              openRemoveDraftConfirm(skill);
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
                {skill.description && <Text type="secondary" className="resource-card-description">{skill.description}</Text>}
                <div className="skill-card-meta-line">
                  <span>{skill.skillKind || 'type: —'}</span>
                  <span>{skill.scope || 'scope: —'}</span>
                  <span>{skill.platformCode || 'platform: —'}</span>
                </div>
                {(skill.tags || []).length > 0 && (
                  <div className="resource-tags-row skill-card-tags-row">
                    {(skill.tags || []).slice(0, 5).map((tag) => (
                      <span key={`${skill.key}-${tag}`} className="resource-tag skill-card-tag">#{tag}</span>
                    ))}
                  </div>
                )}
                <div className="resource-card-footer skill-card-footer">
                  <span className="resource-chip skill-card-chip">{skill.codingAgent || 'no agent'}</span>
                  <span className="skill-card-footer-item">TEAM: {skill.teamCode || 'no team'}</span>
                </div>
                </Card>
              );
              return skill.scope === 'team' ? (
                <Tooltip key={skill.key} title={TEAM_SCOPE_TOOLTIP}>
                  {card}
                </Tooltip>
              ) : card;
            })}
          </div>
        )}
        {!loading && skills.length > 0 && (
          <div className="skills-list-footer">
            <div className="skills-list-footer-center">
              {hasMore && (
                <Button
                  type="default"
                  onClick={() => loadSkills({ cursor: nextCursor, append: true })}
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
        title="Deprecate skill?"
        open={!!deprecateTarget}
        onCancel={() => setDeprecateTarget(null)}
        onOk={requestDeprecation}
        okText="Deprecate"
        cancelText="Cancel"
        confirmLoading={deprecating}
      >
        <div style={{ display: 'grid', gap: 8 }}>
          <Text>
            A publication request will be created for <span className="mono">{deprecateTarget?.canonical || deprecateTarget?.skillId}</span> with lifecycle_status=deprecated.
          </Text>
          <Text type="secondary">
            {deprecateTarget?.scope === 'team'
              ? 'After approval, deprecation will be finalized in DB without PR.'
              : 'After approval, deprecation will be published via Pull Request to catalog.'}
          </Text>
          <Text type="secondary">
            After publication this skill will be excluded from new flow selections.
          </Text>
        </div>
      </Modal>
    </div>
  );
}
