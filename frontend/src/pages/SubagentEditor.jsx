import { useEffect, useMemo, useRef, useState } from 'react';
import { Button, Card, Input, Modal, Select, Space, Typography } from 'antd';
import Editor from '@monaco-editor/react';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { useLocation, useParams } from 'react-router-dom';
import HeaderActionsPortal from '../components/HeaderActionsPortal.jsx';
import StatusTag from '../components/StatusTag.jsx';
import { useAuth } from '../auth/AuthContext.jsx';
import { apiRequest } from '../api/request.js';
import { message } from '../ui/notifications.js';
import { useThemeMode } from '../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../utils/monacoTheme.js';
import { applyCatalogIdInput, applyCatalogScopeChange } from '../utils/catalogIdScope.js';
import { confirmOrganizationReplacement, hasPublishedOrganizationConflict } from '../utils/catalogPublishGuard.js';
import { v4 as uuidv4 } from 'uuid';

const { Title, Text } = Typography;

const splitFrontmatter = (markdown = '') => {
  const normalized = markdown.replace(/\r\n/g, '\n').replace(/\r/g, '\n');
  const lines = normalized.split('\n');
  if (lines.length === 0 || lines[0].trim() !== '---') {
    return { frontmatter: null, body: markdown };
  }
  let endIndex = -1;
  for (let i = 1; i < lines.length; i += 1) {
    if (lines[i].trim() === '---') {
      endIndex = i;
      break;
    }
  }
  if (endIndex === -1) {
    return { frontmatter: null, body: markdown };
  }
  return {
    frontmatter: lines.slice(1, endIndex).join('\n').trimEnd(),
    body: lines.slice(endIndex + 1).join('\n'),
  };
};

const codingAgentOptions = [
  { value: 'qwen', label: 'qwen' },
  { value: 'gigacode', label: 'gigacode' },
  { value: 'claude', label: 'claude' },
  { value: 'codex', label: 'codex' },
  { value: 'opencode', label: 'opencode' },
];
const scopeOptions = [
  { value: 'organization', label: 'Organization' },
  { value: 'team', label: 'Team' },
];
const LOCKED_PUBLICATION_STATUSES = new Set(['pending_approval', 'approved', 'publishing', 'published']);
const DEFAULT_VERSION = '0.1';

const requiredLabel = (label) => `${label} *`;
const normalizePublicationStatus = (publication, status) => (
  publication || (status === 'published' ? 'published' : '')
);
const parseMajorMinor = (version) => {
  const normalized = (version || '').trim() || DEFAULT_VERSION;
  const match = normalized.match(/^(\d+)\.(\d+)$/);
  if (!match) return { major: 0, minor: 0, valid: false };
  return { major: Number(match[1]), minor: Number(match[2]), valid: true };
};
const compareVersions = (a, b) => (a.major === b.major ? a.minor - b.minor : a.major - b.major);
const getLatestVersion = (versions, status) => {
  let best = null;
  versions.filter((item) => !status || item.status === status).forEach((item) => {
    const parsed = parseMajorMinor(item.value);
    if (!parsed.valid) return;
    if (!best || compareVersions(parsed, best.parsed) > 0) best = { value: item.value, parsed };
  });
  return best ? best.value : '';
};
const getMaxPublishedMajor = (versions) => {
  let maxMajor = null;
  versions.forEach((item) => {
    if (item.status !== 'published') return;
    const parsed = parseMajorMinor(item.value);
    if (!parsed.valid) return;
    if (maxMajor === null || parsed.major > maxMajor) maxMajor = parsed.major;
  });
  return maxMajor;
};
const getMaxPublishedMinorForMajor = (versions, major) => {
  let maxMinor = null;
  versions.forEach((item) => {
    if (item.status !== 'published') return;
    const parsed = parseMajorMinor(item.value);
    if (!parsed.valid || parsed.major !== major) return;
    if (maxMinor === null || parsed.minor > maxMinor) maxMinor = parsed.minor;
  });
  return maxMinor;
};
const getDraftForMajor = (versions, major) => (
  versions.find((item) => {
    if (item.status !== 'draft') return false;
    const parsed = parseMajorMinor(item.value);
    return parsed.valid && parsed.major === major;
  })
);

const defaultDefinition = (agent) => {
  if (agent === 'codex') {
    return 'name = "subagent-name"\ndescription = "When to use this subagent."\ndeveloper_instructions = """\nDescribe the specialist role, constraints, and expected output.\n"""\n';
  }
  return '---\nname: subagent-name\ndescription: When to use this subagent.\nmodel: inherit\n---\n\nDescribe the specialist role, constraints, and expected output.\n';
};

export default function SubagentEditor() {
  const { user } = useAuth();
  const canManageCatalog = user?.roles?.includes('ADMIN') || user?.roles?.includes('FLOW_CONFIGURATOR');
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const { subagentId: subagentIdParam } = useParams();
  const location = useLocation();
  const isCreateRoute = location.pathname.endsWith('/subagents/create');

  const [selectedSubagentId, setSelectedSubagentId] = useState(null);
  const [resourceVersion, setResourceVersion] = useState(0);
  const [subagentVersion, setSubagentVersion] = useState('');
  const [baseVersion, setBaseVersion] = useState('');
  const [versionOptions, setVersionOptions] = useState([]);
  const [currentStatus, setCurrentStatus] = useState(isCreateRoute ? 'draft' : '');
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [subagentId, setSubagentId] = useState('');
  const [codingAgent, setCodingAgent] = useState('qwen');
  const [teamCode, setTeamCode] = useState('');
  const [scope, setScope] = useState('team');
  const [platformCode, setPlatformCode] = useState('FRONT');
  const [tags, setTags] = useState([]);
  const [tagOptions, setTagOptions] = useState([]);
  const [lifecycleStatus, setLifecycleStatus] = useState('active');
  const [publicationStatus, setPublicationStatus] = useState('');
  const [publishedPrUrl, setPublishedPrUrl] = useState('');
  const [forkedFrom, setForkedFrom] = useState('');
  const [definitionContent, setDefinitionContent] = useState(defaultDefinition('qwen'));
  const [isNewSubagent, setIsNewSubagent] = useState(true);
  const [isEditing, setIsEditing] = useState(isCreateRoute);
  const [saving, setSaving] = useState(false);
  const [publishDialogOpen, setPublishDialogOpen] = useState(false);
  const [publishVariant, setPublishVariant] = useState('minor');
  const editorRef = useRef(null);
  const previewRef = useRef(null);
  const isSyncingScroll = useRef(false);

  const previewContent = useMemo(() => splitFrontmatter(definitionContent), [definitionContent]);
  const latestPublishedVersion = getLatestVersion(versionOptions, 'published');
  const currentParsed = parseMajorMinor(subagentVersion || baseVersion || latestPublishedVersion || DEFAULT_VERSION);
  const currentMajor = currentParsed.valid ? currentParsed.major : parseMajorMinor(DEFAULT_VERSION).major;
  const maxMinorForMajor = getMaxPublishedMinorForMajor(versionOptions, currentMajor);
  const nextDraftVersion = maxMinorForMajor !== null
    ? `${currentMajor}.${maxMinorForMajor + 1}`
    : (currentMajor === parseMajorMinor(DEFAULT_VERSION).major && !latestPublishedVersion ? DEFAULT_VERSION : `${currentMajor}.0`);
  const draftForMajor = getDraftForMajor(versionOptions, currentMajor);
  const publishVersion = draftForMajor ? draftForMajor.value : nextDraftVersion;
  const maxPublishedMajor = getMaxPublishedMajor(versionOptions);
  const releaseVersion = `${maxPublishedMajor === null ? 1 : maxPublishedMajor + 1}.0`;
  const publishActionLabel = scope === 'organization'
    ? 'Publish to remote git'
    : 'Publish to local catalog';
  const publicationStatusValue = (publicationStatus || '').toLowerCase();
  const hasPublicationRequest = LOCKED_PUBLICATION_STATUSES.has(publicationStatusValue);
  const canEditCurrentDraft = canManageCatalog && currentStatus === 'draft' && !hasPublicationRequest;
  const canDeleteDraft = canManageCatalog
    && !!selectedSubagentId
    && !!subagentVersion
    && currentStatus === 'draft'
    && !hasPublicationRequest;
  const isReadOnly = !isEditing || !canManageCatalog;
  const editorLanguage = codingAgent === 'codex' ? 'toml' : 'markdown';

  const versionSelectOptions = useMemo(() => versionOptions.map((item) => ({
    value: item.value,
    label: `${item.value} · ${item.status}${item.publicationStatus ? ` · ${item.publicationStatus}` : ''}`,
  })), [versionOptions]);

  const loadTags = async () => {
    try {
      const data = await apiRequest('/subagents/tags');
      setTagOptions((data || []).map((tag) => ({ value: tag, label: tag })));
    } catch {
      setTagOptions([]);
    }
  };

  const applyLoadedSubagent = (data) => {
    setSelectedSubagentId(data.subagent_id);
    setSubagentId(data.subagent_id || '');
    setName(data.name || '');
    setDescription(data.description || '');
    setCodingAgent(data.coding_agent || 'qwen');
    setTeamCode(data.team_code || '');
    setPlatformCode(data.platform_code || 'FRONT');
    setTags(data.tags || []);
    setScope(data.scope || 'team');
    setLifecycleStatus(data.lifecycle_status || 'active');
    setForkedFrom(data.forked_from || '');
    setDefinitionContent(data.definition_content || defaultDefinition(data.coding_agent || 'qwen'));
    setResourceVersion(data.resource_version ?? 0);
    setSubagentVersion(data.version || '');
    setCurrentStatus(data.status || '');
    setPublicationStatus(normalizePublicationStatus(data.publication_status, data.status));
    setPublishedPrUrl(data.published_pr_url || '');
    setIsNewSubagent(false);
    setIsEditing(false);
  };

  const loadVersions = async (targetId) => {
    if (!targetId) return [];
    const data = await apiRequest(`/subagents/${targetId}/versions`);
    const options = (data || []).map((item) => ({
      value: item.version,
      status: item.status,
      publicationStatus: item.publication_status,
      resourceVersion: item.resource_version,
      scope: item.scope || 'organization',
    }));
    setVersionOptions(options);
    return options;
  };

  const loadSubagent = async (targetId) => {
    try {
      const data = await apiRequest(`/subagents/${targetId}`);
      applyLoadedSubagent(data);
      await loadVersions(targetId);
    } catch (err) {
      message.errorFrom(err, 'Failed to load subagent');
    }
  };

  useEffect(() => {
    configureMonacoThemes();
  }, []);

  useEffect(() => {
    loadTags();
    if (isCreateRoute || !subagentIdParam) {
      setIsNewSubagent(true);
      setIsEditing(true);
      return;
    }
    loadSubagent(subagentIdParam);
  }, [isCreateRoute, subagentIdParam]);

  const loadVersion = async (value) => {
    if (!selectedSubagentId || !value) return;
    try {
      const data = await apiRequest(`/subagents/${selectedSubagentId}/versions/${value}`);
      applyLoadedSubagent(data);
    } catch (err) {
      message.errorFrom(err, 'Failed to load version');
    }
  };

  const applyAgentTemplate = (nextAgent) => {
    setCodingAgent(nextAgent);
    if (!definitionContent.trim() || definitionContent === defaultDefinition(codingAgent)) {
      setDefinitionContent(defaultDefinition(nextAgent));
    }
  };

  const handleSubagentIdChange = (value) => {
    setSubagentId(applyCatalogIdInput(value));
  };

  const handleScopeChange = (nextScope) => {
    const result = applyCatalogScopeChange(nextScope, subagentId);
    setScope(result.scope);
    setSubagentId(result.id);
  };

  const validateBeforeSave = () => {
    if (!name.trim()) return message.error('Name is required'), false;
    if (!description.trim()) return message.error('Description is required'), false;
    if (!subagentId.trim()) return message.error('subagent_id is required'), false;
    if (!codingAgent) return message.error('coding_agent is required'), false;
    if (!teamCode.trim()) return message.error('team_code is required'), false;
    if (!definitionContent.trim()) return message.error('definition_content is required'), false;
    return true;
  };

  const saveSubagent = async ({ publish = false, release = false } = {}) => {
    if (!validateBeforeSave()) return false;
    const normalizedSubagentId = subagentId.trim();
    if (
      publish
      && scope === 'organization'
      && hasPublishedOrganizationConflict(versionOptions)
      && !(await confirmOrganizationReplacement('Subagent', normalizedSubagentId))
    ) {
      return false;
    }
    setSaving(true);
    try {
      const response = await apiRequest(`/subagents/${normalizedSubagentId}/save`, {
        method: 'POST',
        headers: {
          'Idempotency-Key': uuidv4(),
        },
        body: JSON.stringify({
          name: name.trim(),
          description: description.trim(),
          subagent_id: normalizedSubagentId,
          coding_agent: codingAgent,
          team_code: teamCode.trim(),
          platform_code: platformCode,
          tags,
          scope,
          lifecycle_status: lifecycleStatus,
          forked_from: forkedFrom || null,
          forked_by: null,
          source_ref: null,
          source_path: null,
          definition_content: definitionContent,
          publish,
          release,
          base_version: baseVersion || subagentVersion || latestPublishedVersion || DEFAULT_VERSION,
          resource_version: resourceVersion,
        }),
      });
      message.success(publish ? 'Publication request created' : 'Subagent saved');
      applyLoadedSubagent(response);
      await loadVersions(response.subagent_id || normalizedSubagentId);
      setPublishDialogOpen(false);
      return true;
    } catch (err) {
      message.errorFrom(err, publish ? 'Failed to publish subagent' : 'Failed to save subagent');
      return false;
    } finally {
      setSaving(false);
    }
  };

  const beginEditDraft = () => {
    if (!canEditCurrentDraft) return;
    setIsEditing(true);
  };

  const startDraftFromPublished = () => {
    if (!canManageCatalog) {
      return;
    }
    if (!latestPublishedVersion) {
      message.error('A published subagent is required to create a new version');
      return;
    }
    const sourceVersion = latestPublishedVersion;
    const sourceId = selectedSubagentId || subagentId;
    if (sourceId && sourceVersion) {
      setForkedFrom(`${sourceId}@${sourceVersion}`);
    }
    setBaseVersion(sourceVersion);
    setCurrentStatus('draft');
    setPublicationStatus('draft');
    setIsEditing(true);
    if (draftForMajor) {
      setResourceVersion(draftForMajor.resourceVersion ?? 0);
      setSubagentVersion(draftForMajor.value || nextDraftVersion);
      return;
    }
    setResourceVersion(0);
    setSubagentVersion(nextDraftVersion);
  };

  const deleteCurrentDraft = async () => {
    if (!canDeleteDraft) {
      return;
    }
    Modal.confirm({
      title: 'Delete draft subagent?',
      content: `Subagent ${selectedSubagentId}@${subagentVersion} will be removed.`,
      okText: 'Delete',
      okButtonProps: { danger: true },
      cancelText: 'Cancel',
      onOk: async () => {
        try {
          await apiRequest(`/subagents/${selectedSubagentId}/versions/${subagentVersion}/draft`, {
            method: 'DELETE',
          });
          message.success('Draft deleted');
          if (selectedSubagentId) {
            await loadSubagent(selectedSubagentId);
          } else {
            startCreate();
          }
        } catch (err) {
          message.errorFrom(err, 'Failed to delete subagent draft');
        }
      },
    });
  };

  const openPublishDialog = () => {
    setPublishVariant('minor');
    setPublishDialogOpen(true);
  };

  const startCreate = () => {
    setSelectedSubagentId(null);
    setResourceVersion(0);
    setSubagentVersion('');
    setBaseVersion('');
    setVersionOptions([]);
    setCurrentStatus('draft');
    setName('');
    setDescription('');
    setSubagentId('');
    setCodingAgent('qwen');
    setTeamCode('');
    setScope('team');
    setPlatformCode('FRONT');
    setTags([]);
    setLifecycleStatus('active');
    setPublicationStatus('');
    setPublishedPrUrl('');
    setForkedFrom('');
    setDefinitionContent(defaultDefinition('qwen'));
    setIsNewSubagent(true);
    setIsEditing(true);
  };

  return (
    <div className="editor-page rule-editor-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space wrap>
            {publishedPrUrl && (
              <Button href={publishedPrUrl} target="_blank" rel="noreferrer">Open PR</Button>
            )}
          </Space>
          <Space wrap>
            {canManageCatalog && !isEditing && (
              currentStatus === 'draft' ? (
                <>
                  <Button type="default" onClick={beginEditDraft} disabled={!canEditCurrentDraft}>
                    Edit
                  </Button>
                  {scope === 'team' ? (
                    <Button
                      color="primary"
                      variant="outlined"
                      disabled={!canEditCurrentDraft}
                      loading={saving}
                      onClick={async () => {
                        const ok = await saveSubagent({ publish: true });
                        if (ok) setIsEditing(false);
                      }}
                    >
                      {publishActionLabel}
                    </Button>
                  ) : (
                    <Button
                      color="primary"
                      variant="outlined"
                      onClick={openPublishDialog}
                      disabled={!canEditCurrentDraft}
                    >
                      {publishActionLabel}
                    </Button>
                  )}
                  {canDeleteDraft && (
                    <Button danger type="default" onClick={deleteCurrentDraft}>Delete draft</Button>
                  )}
                </>
              ) : (
                <Button type="primary" onClick={startDraftFromPublished}>
                  {`Create new version ${nextDraftVersion}`}
                </Button>
              )
            )}
            {canManageCatalog && isEditing && (
              <>
                <Button onClick={() => (isNewSubagent ? startCreate() : loadSubagent(selectedSubagentId))}>Cancel</Button>
                <Button type="primary" onClick={() => saveSubagent()} loading={saving}>Save</Button>
              </>
            )}
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="split-layout rule-editor-layout subagent-editor-layout">
        <Card className="editor-panel">
          {isEditing ? (
            <div className="editor-split">
              <div className="editor-pane">
                <Text strong>Source</Text>
                <div className="editor-pane-body">
                  <Editor
                    height="100%"
                    language={editorLanguage}
                    theme={monacoTheme}
                    value={definitionContent}
                    onChange={(value) => setDefinitionContent(value || '')}
                    onMount={(editor, monaco) => {
                      editorRef.current = editor;
                      if (monaco) {
                        configureMonacoThemes(monaco);
                        monaco.editor.setTheme(monacoTheme);
                      }
                      editor.onDidScrollChange(() => {
                        if (isSyncingScroll.current) return;
                        const previewEl = previewRef.current;
                        if (!previewEl) return;
                        const layout = editor.getLayoutInfo();
                        const editorScrollRange = editor.getScrollHeight() - layout.height;
                        const editorRatio = editorScrollRange > 0
                          ? editor.getScrollTop() / editorScrollRange
                          : 0;
                        const previewScrollRange = previewEl.scrollHeight - previewEl.clientHeight;
                        isSyncingScroll.current = true;
                        previewEl.scrollTop = previewScrollRange * editorRatio;
                        requestAnimationFrame(() => {
                          isSyncingScroll.current = false;
                        });
                      });
                    }}
                    options={{
                      minimap: { enabled: false },
                      readOnly: isReadOnly,
                      selectionHighlight: false,
                      occurrencesHighlight: 'off',
                      wordHighlight: 'off',
                      wordHighlightDelay: 0,
                      renderLineHighlight: 'none',
                      fontFamily: "'Monaco', 'Menlo', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
                      fontSize: 14,
                      lineHeight: 25,
                      wordWrap: 'on',
                      scrollBeyondLastLine: false,
                    }}
                  />
                </div>
              </div>
              <div className="editor-pane">
                <Text strong>Preview</Text>
                <div
                  className="editor-pane-body markdown-preview"
                  ref={previewRef}
                  onScroll={(event) => {
                    if (isSyncingScroll.current) return;
                    const editor = editorRef.current;
                    if (!editor) return;
                    const target = event.currentTarget;
                    const previewScrollRange = target.scrollHeight - target.clientHeight;
                    const ratio = previewScrollRange > 0 ? target.scrollTop / previewScrollRange : 0;
                    const scrollHeight = editor.getScrollHeight();
                    const layout = editor.getLayoutInfo();
                    const editorScrollRange = scrollHeight - layout.height;
                    isSyncingScroll.current = true;
                    editor.setScrollTop(editorScrollRange * ratio);
                    requestAnimationFrame(() => {
                      isSyncingScroll.current = false;
                    });
                  }}
                >
                  {codingAgent === 'codex' ? (
                    <pre className="frontmatter-block">{definitionContent || ''}</pre>
                  ) : (
                    <>
                      {previewContent.frontmatter && (
                        <pre className="frontmatter-block">{`---\n${previewContent.frontmatter}\n---`}</pre>
                      )}
                      <ReactMarkdown remarkPlugins={[remarkGfm]}>
                        {previewContent.body || ''}
                      </ReactMarkdown>
                    </>
                  )}
                </div>
              </div>
            </div>
          ) : (
            <div className="editor-pane">
              <Text className="muted">{codingAgent === 'codex' ? `${subagentId || 'subagent'}.toml` : `${subagentId || 'subagent'}.md`}</Text>
              <div className="editor-pane-body markdown-preview">
                {codingAgent === 'codex' ? (
                  <pre className="frontmatter-block">{definitionContent || ''}</pre>
                ) : (
                  <>
                    {previewContent.frontmatter && (
                      <pre className="frontmatter-block">{`---\n${previewContent.frontmatter}\n---`}</pre>
                    )}
                    <ReactMarkdown remarkPlugins={[remarkGfm]}>
                      {previewContent.body || ''}
                    </ReactMarkdown>
                  </>
                )}
              </div>
            </div>
          )}
        </Card>

        <div className="side-panel">
          <Card className="skill-fields-panel">
            <div className="rule-fields-header">
              <Title level={5} style={{ margin: 0 }}>Subagent fields</Title>
              {!isNewSubagent && versionSelectOptions.length > 0 ? (
                <Select
                  value={subagentVersion || undefined}
                  options={versionSelectOptions}
                  onChange={loadVersion}
                  className="rule-version-select"
                  placeholder="Version"
                  disabled={isEditing}
                />
              ) : (
                <span className="rule-version-pill">new</span>
              )}
            </div>
            <div style={{ marginTop: 8 }}>
              <Text className="muted">{requiredLabel('Coding agent')}</Text>
              <Select
                value={codingAgent || undefined}
                options={codingAgentOptions}
                onChange={applyAgentTemplate}
                placeholder="Select coding agent"
                title="Which coding agent this subagent is executed with."
                style={{ width: '100%', marginTop: 4 }}
                disabled={isReadOnly}
              />
            </div>
            <div style={{ marginTop: 12 }}>
              <Text className="muted">{requiredLabel('Name')}</Text>
              <Input
                value={name}
                onChange={(event) => setName(event.target.value)}
                placeholder="Reviewer"
                title="Short display name of the subagent in the catalog."
                style={{ marginTop: 4 }}
                disabled={isReadOnly}
              />
            </div>
            <div style={{ marginTop: 12 }}>
              <Text className="muted">{requiredLabel('ID Subagent')}</Text>
              <Input
                value={subagentId}
                onChange={(event) => handleSubagentIdChange(event.target.value)}
                placeholder="reviewer"
                title="Stable subagent identifier used in canonical_name and references."
                style={{ marginTop: 4 }}
                disabled={isReadOnly || !!selectedSubagentId}
              />
            </div>
            <div style={{ marginTop: 12 }}>
              <Text className="muted">{requiredLabel('Description')}</Text>
              <Input.TextArea
                rows={4}
                value={description}
                onChange={(event) => setDescription(event.target.value)}
                placeholder="Brief description of the Subagent purpose"
                title="Short subagent purpose description for search and cards."
                style={{ marginTop: 4 }}
                disabled={isReadOnly}
              />
            </div>
            <div style={{ marginTop: 12 }}>
              <Text className="muted">{requiredLabel('Team code')}</Text>
              <Input
                value={teamCode}
                onChange={(event) => setTeamCode(event.target.value)}
                placeholder="platform-team"
                title="Owner team code for this subagent."
                style={{ marginTop: 4 }}
                disabled={isReadOnly}
              />
            </div>
            <div style={{ marginTop: 12 }}>
              <Text className="muted">{requiredLabel('Scope')}</Text>
              <Select
                value={scope || undefined}
                options={scopeOptions}
                onChange={handleScopeChange}
                placeholder="Select scope"
                style={{ width: '100%', marginTop: 4 }}
                disabled={isReadOnly}
              />
            </div>
            <div style={{ marginTop: 12 }}>
              <Text className="muted">Tags</Text>
              <Select
                mode="tags"
                value={tags}
                options={tagOptions}
                onChange={setTags}
                placeholder="Add tags"
                title="Tags used for filtering and search."
                style={{ width: '100%', marginTop: 4 }}
                disabled={isReadOnly}
              />
            </div>
            {!isCreateRoute && (
              <div style={{ marginTop: 12 }}>
                <Text className="muted">Publication status</Text>
                <div style={{ marginTop: 4 }}>
                  <StatusTag value={publicationStatus || (currentStatus === 'published' ? 'published' : 'draft')} />
                </div>
              </div>
            )}
          </Card>
        </div>
      </div>

      <Modal
        title="Request publication"
        open={publishDialogOpen}
        onCancel={() => setPublishDialogOpen(false)}
        onOk={() => saveSubagent({ publish: true, release: publishVariant === 'major' })}
        confirmLoading={saving}
        okText="Request publication"
      >
        <Space direction="vertical" style={{ width: '100%' }}>
          <Select
            value={publishVariant}
            onChange={setPublishVariant}
            options={[
              { value: 'minor', label: `Publish version -> ${publishVersion}` },
              { value: 'major', label: `Breaking update -> ${releaseVersion}` },
            ]}
            style={{ width: '100%' }}
          />
          <Text type="secondary">Organization scope creates a catalog PR; team scope is published directly for privileged users.</Text>
        </Space>
      </Modal>
    </div>
  );
}
