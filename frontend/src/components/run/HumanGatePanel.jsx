import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Collapse,
  ConfigProvider,
  Drawer,
  Empty,
  Input,
  Modal,
  Progress,
  Row,
  Select,
  Space,
  Switch,
  Tag,
  Typography,
  message,
} from 'antd';
import {
  CommentOutlined,
  DeleteOutlined,
  ReloadOutlined,
  SendOutlined,
} from '@ant-design/icons';
import HeaderBreadcrumbChipsPortal from '../HeaderBreadcrumbChipsPortal.jsx';
import StatusTag from '../StatusTag.jsx';
import { isHumanForm, validateHumanForm } from '../HumanFormViewer.jsx';
import CodeChangesWorkbench from '../code/CodeChangesWorkbench.jsx';
import { createGateCodeDataSource } from '../code/gateCodeDataSource.js';
import { matchesAnyEditablePath, matchesEditablePath } from '../../utils/codeReview.js';
import { apiRequest } from '../../api/request.js';
import { useAuth } from '../../auth/AuthContext.jsx';
import { isPlatformOperator } from '../../auth/roleModel.js';

const { Title, Text } = Typography;
const TAKEOVER_NO_NEW_COMMITS_CONFLICT = 'conflict: Takeover branch has no new commits to continue';
const TAKEOVER_PANEL_CONFIG = {
  start: {
    drawerTitle: 'Human Takeover',
    kicker: 'Current action',
    title: 'You are starting human takeover for this gate.',
    description: 'Runtime will freeze this gate, snapshot and push the current work branch, then hand control to you so you can continue in the remote repository.',
    followUp: 'Next: make changes in the remote repository, commit and push them, then come back here and click Pull Diff.',
    submitText: 'Start takeover',
    submitAction: 'takeover-start',
    showExpectedRemoteHeadSha: false,
  },
  continue: {
    drawerTitle: 'End Human Takeover',
    kicker: 'Current action',
    title: 'You are ending human takeover for this gate.',
    description: 'After you pull the latest remote changes into this gate and verify the diff, press End Takeover to resume the flow.',
    followUp: null,
    submitText: 'End Takeover',
    submitAction: 'takeover-continue',
    showExpectedRemoteHeadSha: true,
  },
};

function shortSha(value) {
  if (!value) {
    return '—';
  }
  return String(value).slice(0, 10);
}

function formatGateAssigneeRoleLabel(role) {
  const normalized = String(role || '').trim();
  if (normalized === 'TEAM_MEMBER') {
    return 'Team Member';
  }
  if (normalized === 'PRODUCT_OWNER') {
    return 'Product Owner';
  }
  return normalized
    .toLowerCase()
    .split('_')
    .filter(Boolean)
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
    .join(' ');
}

function isNoNewTakeoverCommitsConflict(error) {
  const messageText = String(error?.message || '');
  return messageText.includes(TAKEOVER_NO_NEW_COMMITS_CONFLICT)
    || messageText.includes('Takeover branch has no new commits to continue');
}

const DISCARD_DESTRUCTIVE_WARNING = 'Discard rollback will reset to the target node checkpoint and remove all downstream changes and gate commits in the current cycle.';

function artifactEditablePath(artifact) {
  return artifact?.workspace_path || artifact?.path || '';
}

function formatRange(range) {
  if (!range) {
    return '';
  }
  return `L${range.startLineNumber}:C${range.startColumn} - L${range.endLineNumber}:C${range.endColumn}`;
}

function buildReworkInstruction(requests) {
  return requests.map((request, index) => {
    const lines = [
      `${index + 1}.`,
      `Path: ${request.path}`,
      `Scope: ${request.scope}`,
      `Instruction: ${request.instruction}`,
    ];
    if (request.range) {
      lines.push(`Range: ${formatRange(request.range)}`);
    }
    if (request.selectedText) {
      lines.push('Selected fragment:');
      lines.push('```');
      lines.push(request.selectedText);
      lines.push('```');
    }
    return lines.join('\n');
  }).join('\n\n');
}

function composeReworkInstruction(instructionFromForm, requests) {
  const parts = [];
  const manual = (instructionFromForm || '').trim();
  const fromRequests = buildReworkInstruction(requests || []);
  if (manual) {
    parts.push(manual);
  }
  if (fromRequests.trim()) {
    parts.push(fromRequests);
  }
  return parts.join('\n\n');
}

function resolveDiscardUnavailableReason(reasonCode) {
  switch (reasonCode) {
    case 'rework_target_missing':
      return 'Rework target node is missing.';
    case 'rework_target_kind_unsupported':
      return 'Rework target must be an AI/Command node.';
    case 'rework_target_checkpoint_disabled':
      return 'Rollback before rework is unavailable because checkpoint creation is disabled on the target node.';
    case 'target_checkpoint_not_found':
      return 'Checkpoint is not available yet for the rework target node.';
    default:
      return 'Discard to checkpoint is currently unavailable.';
  }
}

function resolveReworkDiscardBlockedReason(reasonCode, blockedByRequests) {
  if (blockedByRequests) {
    return 'Rollback is disabled because there are pending rework requests. Select "Keep changes" and run rework to apply the requested edits.';
  }
  return resolveDiscardUnavailableReason(reasonCode);
}

const EMPTY_REQUEST_DRAFT = {
  scope: 'file',
  path: '',
  selectedText: '',
  range: null,
  instruction: '',
};

function resolvePortalContainer() {
  if (typeof document === 'undefined') {
    return null;
  }
  return document.fullscreenElement || document.body;
}

export default function HumanGatePanel({ runId, gateId, onResolved, compact = false }) {
  const { user, loading: authLoading } = useAuth();

  const [run, setRun] = useState(null);
  const [gate, setGate] = useState(null);
  const [changes, setChanges] = useState([]);
  const [summary, setSummary] = useState({ files_changed: 0, added_lines: 0, removed_lines: 0, status_label: '—' });
  const [takeoverReview, setTakeoverReview] = useState({ baseHeadSha: '', headSha: '' });
  const [focusFilePath, setFocusFilePath] = useState('');
  const [viewedFiles, setViewedFiles] = useState(new Set());
  const [viewedTotal, setViewedTotal] = useState(0);
  const [selectedPath, setSelectedPath] = useState('');
  const [gateBuffer, setGateBuffer] = useState({}); // path -> edited content (lifted from workbench)
  const [loading, setLoading] = useState(false);
  // Гейт не поллит: workbench перечитывает changes/diff, когда бампаем refreshKey (после refresh()).
  const [workbenchRefreshKey, setWorkbenchRefreshKey] = useState(0);

  const [approveComment, setApproveComment] = useState('');
  const [reworkComment, setReworkComment] = useState('');
  const [reworkInstruction, setReworkInstruction] = useState('');
  const [takeoverComment, setTakeoverComment] = useState('');
  const [takeoverExpectedRemoteHeadSha, setTakeoverExpectedRemoteHeadSha] = useState('');
  const [takeoverPanelMode, setTakeoverPanelMode] = useState(null);
  const [submitting, setSubmitting] = useState(null);

  const [activeActionPanel, setActiveActionPanel] = useState(null);
  const [chatOpen, setChatOpen] = useState(false);
  const [chatHistory, setChatHistory] = useState([]);
  const [chatInput, setChatInput] = useState('');
  const [chatLoading, setChatLoading] = useState(false);
  const chatBottomRef = useRef(null);
  const [reworkRequests, setReworkRequests] = useState([]);
  const [addRequestModalOpen, setAddRequestModalOpen] = useState(false);
  const [requestDraft, setRequestDraft] = useState(EMPTY_REQUEST_DRAFT);
  const [keepChanges, setKeepChanges] = useState(true);
  const [reworkSessionPolicy, setReworkSessionPolicy] = useState('new_session');
  const [portalContainer, setPortalContainer] = useState(() => resolvePortalContainer());

  const isInput = gate?.gate_kind === 'human_input';
  const isApproval = gate?.gate_kind === 'human_approval';
  const gateAssigneeRole = String(gate?.assignee_role || '').trim();
  const gateAssigneeRoleLabel = formatGateAssigneeRoleLabel(gateAssigneeRole);
  const gateActionLabel = isInput ? 'input' : 'approval';
  const userRoles = Array.isArray(user?.roles) ? user.roles : [];
  const isGateWaitingForAnotherRole = !authLoading
    && !!gateAssigneeRole
    && !isPlatformOperator(user)
    && !userRoles.includes(gateAssigneeRole);
  const gateRoleWarningText = `This gate is waiting for ${gateAssigneeRoleLabel} ${gateActionLabel}`;
  const canUseRework = isInput || isApproval;
  const reworkDiscardUnavailableReason = gate?.payload?.rework_discard_unavailable_reason || '';
  const forceKeepChanges = reworkDiscardUnavailableReason === 'rework_target_checkpoint_disabled';
  const runAiSessionMode = run?.ai_session_mode || null;
  const isIsolatedAttemptSessionMode = runAiSessionMode === 'isolated_attempt_sessions';
  const isSharedRunSessionMode = runAiSessionMode === 'shared_run_session';
  const effectiveKeepChanges = forceKeepChanges ? true : keepChanges;
  const reworkMode = effectiveKeepChanges ? 'keep' : 'discard';
  const reworkDiscardAvailable = gate?.payload?.rework_discard_available === true;
  const isDiscardPolicy = reworkMode === 'discard';
  const hasAnyReworkRequests = reworkRequests.length > 0;
  const discardBlockedByRequests = reworkDiscardAvailable && hasAnyReworkRequests;
  const effectiveDiscardAvailable = reworkDiscardAvailable && !discardBlockedByRequests;
  const reworkDiscardBlockedReason = resolveReworkDiscardBlockedReason(reworkDiscardUnavailableReason, discardBlockedByRequests);
  const reworkDiscardBlocked = isDiscardPolicy && !effectiveDiscardAvailable;
  const showSessionPolicySelector = effectiveKeepChanges && isIsolatedAttemptSessionMode;
  const effectiveSessionPolicy = !effectiveKeepChanges
    ? 'new_session'
    : (isIsolatedAttemptSessionMode ? reworkSessionPolicy : 'resume_previous_session');
  const hasManualReworkInstruction = !!(reworkInstruction || '').trim();
  const canSubmitRework = canUseRework
    ? (hasAnyReworkRequests || hasManualReworkInstruction)
    : hasManualReworkInstruction;
  const userInstructions = gate?.payload?.user_instructions || '';
  const takeoverPayload = gate?.payload && typeof gate.payload === 'object' && !Array.isArray(gate.payload)
    ? gate.payload
    : {};
  const isTakeoverInProgress = gate?.status === 'takeover_in_progress' || run?.status === 'human_takeover';
  const canStartTakeover = isApproval && gate?.status === 'awaiting_decision' && run?.status === 'waiting_gate';
  const canContinueTakeover = isApproval && isTakeoverInProgress;
  const takeoverPanelConfig = useMemo(() => (
    takeoverPanelMode ? TAKEOVER_PANEL_CONFIG[takeoverPanelMode] || null : null
  ), [takeoverPanelMode]);
  const editableArtifacts = useMemo(
    () => (Array.isArray(gate?.payload?.human_input_artifacts) ? gate.payload.human_input_artifacts : []),
    [gate?.payload?.human_input_artifacts],
  );
  const editablePaths = useMemo(
    () => editableArtifacts.map((artifact) => artifactEditablePath(artifact)).filter(Boolean),
    [editableArtifacts],
  );

  // Локальный список изменений нужен только для summary-карточки и takeover-empty-state:
  // сам просмотр/список файлов теперь рендерит CodeChangesWorkbench (см. ниже) через свой
  // dataSource. Для human_input фильтруем по editable-путям — так же, как workbench.filterPaths.
  const filteredChanges = useMemo(() => {
    const list = (changes || []).filter((item) => item.path);
    if (!isInput) {
      return list;
    }
    return list.filter((item) => matchesAnyEditablePath(item.path, editablePaths));
  }, [changes, editablePaths, isInput]);
  const showTakeoverEmptyDiffState = isTakeoverInProgress && filteredChanges.length === 0;

  const viewedCount = viewedFiles.size;
  const totalFiles = viewedTotal;

  // Data source, привязывающий общий workbench к эндпоинтам гейта. Пересобираем по gateId и
  // (для takeover-диффа) review head SHA. Бамп workbenchRefreshKey заставляет workbench
  // перечитать changes/diff после ручного refresh().
  const gateDataSource = useMemo(
    () => createGateCodeDataSource(gateId, {
      reviewHeadSha: isTakeoverInProgress ? takeoverReview.headSha : undefined,
    }),
    [gateId, isTakeoverInProgress, takeoverReview.headSha],
  );

  const handleViewedChange = useCallback((viewedPathsArr, total) => {
    setViewedFiles(new Set(viewedPathsArr));
    setViewedTotal(total);
  }, []);

  // Буфер правок поднимается из workbench (useCodeWorkbench.editedByPath) — submitInput
  // собирает изменённые артефакты из него. Ключ буфера — selectedPath workbench'а (git-path),
  // который для editable-артефактов совпадает (по matchesAnyEditablePath) с artifact.path.
  const handleBufferChange = useCallback((buf) => setGateBuffer(buf || {}), []);

  const selectedEditable = useMemo(() => {
    if (!isInput || !selectedPath) {
      return null;
    }
    return editableArtifacts.find((artifact) => (
      matchesAnyEditablePath(selectedPath, [artifactEditablePath(artifact)])
    )) || null;
  }, [editableArtifacts, isInput, selectedPath]);
  const selectedIsEditable = !!selectedEditable;

  const goBack = () => onResolved?.();

  const refresh = async () => {
    if (!runId || !gateId) {
      return;
    }
    setLoading(true);
    try {
      const runData = await apiRequest(`/runs/${runId}`);
      const currentGate = runData?.current_gate;
      if (!currentGate || currentGate.gate_id !== gateId) {
        message.warning('Gate is no longer active');
        goBack();
        return;
      }
      setRun(runData);
      setGate(currentGate);
      const currentAssigneeRole = String(currentGate?.assignee_role || '').trim();
      const currentUserRoles = Array.isArray(user?.roles) ? user.roles : [];
      const gateBelongsToAnotherRole = !authLoading
        && !!currentAssigneeRole
        && !isPlatformOperator(user)
        && !currentUserRoles.includes(currentAssigneeRole);
      if (gateBelongsToAnotherRole) {
        setChanges([]);
        setSummary({ files_changed: 0, added_lines: 0, removed_lines: 0, status_label: '—' });
        setTakeoverReview({ baseHeadSha: '', headSha: '' });
        setSelectedPath('');
        setFocusFilePath('');
        return;
      }
      const changesData = await apiRequest(`/gates/${gateId}/changes`);
      setChanges(changesData.git_changes || []);
      setSummary(changesData.git_summary || { files_changed: 0, added_lines: 0, removed_lines: 0, status_label: '—' });
      setTakeoverReview({
        baseHeadSha: changesData.review_base_head_sha || '',
        headSha: changesData.review_head_sha || '',
      });
      setFocusFilePath(changesData.focus_file_path || '');
      // Гейт не поллит — заставляем workbench перечитать changes/diff после ручного refresh().
      setWorkbenchRefreshKey((prev) => prev + 1);
    } catch (err) {
      message.error(err.message || 'Failed to load gate');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    refresh();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, gateId]);

  useEffect(() => {
    const handleFullscreenChange = () => setPortalContainer(resolvePortalContainer());
    document.addEventListener('fullscreenchange', handleFullscreenChange);
    handleFullscreenChange();
    return () => {
      document.removeEventListener('fullscreenchange', handleFullscreenChange);
    };
  }, []);

  useEffect(() => {
    setKeepChanges(gate?.payload?.rework_keep_changes !== false);
  }, [gate?.gate_id, gate?.resource_version, gate?.payload?.rework_keep_changes]);

  useEffect(() => {
    setReworkSessionPolicy('new_session');
  }, [gate?.gate_id, gate?.resource_version]);

  useEffect(() => {
    setTakeoverComment('');
    setTakeoverExpectedRemoteHeadSha('');
    setTakeoverPanelMode(null);
  }, [gate?.gate_id, gate?.resource_version]);

  useEffect(() => {
    if (discardBlockedByRequests && !keepChanges) {
      setKeepChanges(true);
      message.info('Discard to checkpoint was disabled because Rework requests are present.');
    }
  }, [discardBlockedByRequests, keepChanges]);

  useEffect(() => {
    if (forceKeepChanges && !keepChanges) {
      setKeepChanges(true);
    }
  }, [forceKeepChanges, keepChanges]);

  const handleKeepChangesToggle = (checked) => {
    if (!checked && forceKeepChanges) {
      message.warning(reworkDiscardBlockedReason);
      return;
    }
    if (!checked && !effectiveDiscardAvailable) {
      message.warning(reworkDiscardBlockedReason);
      return;
    }
    setKeepChanges(checked);
  };

  const openChat = async () => {
    setChatOpen(true);
    if (chatHistory.length === 0 && gateId) {
      try {
        const data = await apiRequest(`/gates/${gateId}/chat`);
        setChatHistory(data || []);
      } catch {
        // ignore, start with empty history
      }
    }
  };

  useEffect(() => {
    if (chatBottomRef.current) {
      chatBottomRef.current.scrollIntoView({ behavior: 'smooth' });
    }
  }, [chatHistory]);

  const sendChatMessage = async () => {
    const question = chatInput.trim();
    if (!question || !gateId) return;
    setChatInput('');
    setChatLoading(true);
    setChatHistory((prev) => [...prev, { id: `tmp-${Date.now()}`, role: 'user', content: question }]);
    try {
      const data = await apiRequest(`/gates/${gateId}/ask`, {
        method: 'POST',
        body: JSON.stringify({ question }),
      });
      setChatHistory((prev) => [...prev, { id: `tmp-agent-${Date.now()}`, role: 'agent', content: data.answer }]);
    } catch (err) {
      message.error(err.message || 'Failed to get answer');
      setChatHistory((prev) => prev.filter((m) => m.id !== `tmp-${Date.now()}`));
    } finally {
      setChatLoading(false);
    }
  };

  // Декорации для активного файла: glyph/line-маркеры на диапазонах уже добавленных
  // rework-запросов текущего пути (совпадение по matchesEditablePath в обе стороны — та же
  // суффикс-семантика, что и filterPaths/editablePaths ниже). Передаются в workbench как проп
  // decorations и рендерятся Monaco-редактором внутри FileEditorPane/DiffViewer.
  const reworkDecorations = useMemo(() => {
    if (!canUseRework || !selectedPath) {
      return [];
    }
    return reworkRequests
      .filter((request) => {
        const path = request?.path || '';
        return matchesEditablePath(path, selectedPath) || matchesEditablePath(selectedPath, path);
      })
      .map((request, index) => ({
        startLineNumber: Number.isInteger(request?.range?.startLineNumber) && request.range.startLineNumber > 0
          ? request.range.startLineNumber
          : 1,
        message: `Rework request #${index + 1}\n\n${request.instruction || ''}`,
      }));
  }, [canUseRework, reworkRequests, selectedPath]);

  // Контекстное меню "Request Rework": FileEditorPane зовёт это с выделением из Monaco
  // ({ selectedText, range }) по правому клику на редакторе. Открывает ту же модалку добавления
  // rework-запроса, что и обычная кнопка "+ Add request", предзаполняя scope/selection/path.
  const openAddRequestFromContext = useCallback((ctx) => {
    if (!selectedPath) {
      message.warning('Select a file first');
      return;
    }
    const hasSelection = !!(ctx?.selectedText && ctx?.range);
    setRequestDraft(hasSelection
      ? { scope: 'selection', path: selectedPath, selectedText: ctx.selectedText, range: ctx.range, instruction: '' }
      : { ...EMPTY_REQUEST_DRAFT, scope: 'file', path: selectedPath });
    setAddRequestModalOpen(true);
  }, [selectedPath]);

  const addReworkRequest = () => {
    const instruction = (requestDraft.instruction || '').trim();
    if (!instruction) {
      message.warning('Instruction is required');
      return;
    }
    const request = {
      id: `${Date.now()}-${Math.random().toString(16).slice(2)}`,
      path: requestDraft.path || selectedPath,
      scope: requestDraft.scope || 'file',
      instruction,
      selectedText: requestDraft.selectedText || '',
      range: requestDraft.range || null,
      createdAt: Date.now(),
    };
    setReworkRequests((prev) => [...prev, request]);
    setAddRequestModalOpen(false);
    setRequestDraft(EMPTY_REQUEST_DRAFT);
    message.success('Rework request added');
  };

  const removeReworkRequest = (id) => {
    setReworkRequests((prev) => prev.filter((item) => item.id !== id));
  };

  const approve = async () => {
    if (!gate) return false;
    setSubmitting('approve');
    try {
      await apiRequest(`/gates/${gate.gate_id}/approve`, {
        method: 'POST',
        body: JSON.stringify({
          expected_gate_version: gate.resource_version,
          comment: approveComment,
          reviewed_artifact_version_ids: [],
        }),
      });
      message.success('Gate approved');
      goBack();
      return true;
    } catch (err) {
      message.error(err.message || 'Failed to approve gate');
      await refresh();
      return false;
    } finally {
      setSubmitting(null);
    }
  };

  const requestRework = async () => {
    if (!gate) return false;
    if (reworkDiscardBlocked) {
      message.warning(reworkDiscardBlockedReason);
      return false;
    }
    if (!canSubmitRework) {
      message.warning('Rework instruction is required');
      return false;
    }
    const mergedInstruction = composeReworkInstruction(reworkInstruction, reworkRequests);
    setSubmitting('rework');
    try {
      await apiRequest(`/gates/${gate.gate_id}/request-rework`, {
        method: 'POST',
        body: JSON.stringify({
          expected_gate_version: gate.resource_version,
          comment: reworkComment,
          instruction: mergedInstruction,
          keep_changes: effectiveKeepChanges,
          session_policy: effectiveSessionPolicy,
          reviewed_artifact_version_ids: [],
        }),
      });
      message.success('Rework requested');
      goBack();
      return true;
    } catch (err) {
      message.error(err.message || 'Failed to request rework');
      await refresh();
      return false;
    } finally {
      setSubmitting(null);
    }
  };

  // Буфер workbench'а ключуется по git-path (например docs/spec.md), а artifact.path —
  // workspace-relative. Находим правку артефакта, сверяя ключи буфера через matchesAnyEditablePath
  // (та же суффикс-семантика, что и filterPaths). Возвращает undefined, если правки нет.
  const bufferContentForArtifact = useCallback((artifact) => {
    const editablePath = artifactEditablePath(artifact);
    if (Object.prototype.hasOwnProperty.call(gateBuffer, artifact.path)) {
      return gateBuffer[artifact.path];
    }
    const matchKey = Object.keys(gateBuffer).find((bufKey) => (
      matchesAnyEditablePath(bufKey, [editablePath])
    ));
    return matchKey === undefined ? undefined : gateBuffer[matchKey];
  }, [gateBuffer]);

  const submitInput = async () => {
    if (!gate) return;
    const changedArtifacts = editableArtifacts
      .map((artifact) => ({
        artifact,
        content: bufferContentForArtifact(artifact),
      }))
      .filter(({ content, artifact }) => content !== undefined && content !== (artifact.content || ''));
    if (changedArtifacts.length === 0) {
      message.warning('No editable artifacts changed');
      return;
    }
    for (const { content } of changedArtifacts) {
      const formError = validateHumanForm(isHumanForm(content));
      if (formError) {
        message.warning(formError);
        return;
      }
    }
    setSubmitting('submit');
    try {
      await gateDataSource.submitBuffer({
        expectedGateVersion: gate.resource_version,
        comment: 'submitted from unified human gate',
        edits: changedArtifacts.map(({ artifact, content }) => ({
          artifactKey: artifact.artifact_key,
          path: artifact.path,
          scope: artifact.scope || 'run',
          content,
        })),
      });
      message.success('Input submitted');
      goBack();
    } catch (err) {
      message.error(err.message || 'Failed to submit input');
      await refresh();
    } finally {
      setSubmitting(null);
    }
  };

  const startTakeover = async () => {
    if (!gate) {
      return false;
    }
    setSubmitting('takeover-start');
    try {
      await apiRequest(`/gates/${gate.gate_id}/takeover/start`, {
        method: 'POST',
        body: JSON.stringify({
          expected_gate_version: gate.resource_version,
          comment: takeoverComment || null,
        }),
      });
      message.success('Human takeover started');
      setTakeoverPanelMode(null);
      await refresh();
      return true;
    } catch (err) {
      message.error(err.message || 'Failed to start takeover');
      await refresh();
      return false;
    } finally {
      setSubmitting(null);
    }
  };

  const continueTakeover = async (allowUnchangedTakeover = false) => {
    if (!gate) {
      return false;
    }
    setSubmitting('takeover-continue');
    try {
      await apiRequest(`/gates/${gate.gate_id}/takeover/continue`, {
        method: 'POST',
        body: JSON.stringify({
          expected_gate_version: gate.resource_version,
          comment: takeoverComment || null,
          expected_remote_head_sha: takeoverExpectedRemoteHeadSha.trim() || null,
          allow_unchanged_takeover: allowUnchangedTakeover,
        }),
      });
      message.success('Takeover changes accepted, resuming flow');
      setTakeoverPanelMode(null);
      if (onResolved) {
        await onResolved();
      } else {
        await refresh();
      }
      return true;
    } catch (err) {
      if (!allowUnchangedTakeover && isNoNewTakeoverCommitsConflict(err)) {
        Modal.confirm({
          title: 'No new remote commits found',
          content: 'The takeover branch has no new remote commits since takeover started. Continue anyway?',
          okText: 'Continue anyway',
          cancelText: 'Cancel',
          onOk: () => continueTakeover(true),
        });
        return false;
      }
      message.error(err.message || 'Failed to continue flow');
      await refresh();
      return false;
    } finally {
      setSubmitting(null);
    }
  };

  const reworkItems = reworkRequests.map((request, idx) => ({
    key: request.id,
    label: `#${idx + 1} • ${request.path} • ${request.scope}`,
    extra: (
      <Button
        type="text"
        danger
        size="small"
        icon={<DeleteOutlined />}
        onClick={(event) => {
          event.stopPropagation();
          removeReworkRequest(request.id);
        }}
      />
    ),
    children: (
      <Space direction="vertical" size={8} style={{ width: '100%' }}>
        {request.range && <Text type="secondary">Range: {formatRange(request.range)}</Text>}
        <Text><Text strong>Instruction:</Text> {request.instruction}</Text>
        {request.selectedText && (
          <pre className="code-block" style={{ margin: 0, maxHeight: 220, overflow: 'auto' }}>{request.selectedText}</pre>
        )}
      </Space>
    ),
  }));

  return (
    <ConfigProvider getPopupContainer={() => portalContainer || document.body}>
      <div className={compact ? 'human-approval-gate-compact' : 'human-approval-gate-page'}>
      {!compact && (
        <HeaderBreadcrumbChipsPortal>
          <StatusTag value={gate?.status || 'awaiting'} />
          {selectedIsEditable && <Tag color="green">Editable</Tag>}
        </HeaderBreadcrumbChipsPortal>
      )}
      {!compact && (
        <div className="page-header">
          <div>
            <Title level={3} style={{ margin: 0 }}>Human Gate</Title>
          </div>
        </div>
      )}

      <Card className="human-approval-summary">
        <div className="human-approval-summary-row">
          <Space size={16} wrap>
            <Text strong>{summary.files_changed || 0} files changed</Text>
            <Text style={{ color: '#16a34a' }}>+{summary.added_lines || 0}</Text>
            <Text style={{ color: '#dc2626' }}>-{summary.removed_lines || 0}</Text>
            <Tag>{summary.status_label || (isInput ? 'Awaiting input' : 'Ready for review')}</Tag>
            {totalFiles > 0 && (
              <span className="hg-viewed-progress">
                <Progress
                  percent={Math.round((viewedCount / totalFiles) * 100)}
                  size="small"
                  style={{ width: 100, marginBottom: 0 }}
                  format={() => `${viewedCount}/${totalFiles}`}
                />
              </span>
            )}
          </Space>
          {!isGateWaitingForAnotherRole && (
            <Space className="human-approval-summary-actions">
              <Button size="small" type="primary" icon={<CommentOutlined />} onClick={openChat}>Ask Agent</Button>
              {isTakeoverInProgress && (
                <Button size="small" icon={<ReloadOutlined />} onClick={refresh} loading={loading}>
                  Pull Diff
                </Button>
              )}
              {isApproval && !isTakeoverInProgress && (
                <Button size="small" type="primary" onClick={() => setActiveActionPanel('approve')}>Approve</Button>
              )}
              {isInput && (
                <Button
                  size="small"
                  onClick={submitInput}
                  loading={submitting === 'submit'}
                  type="primary"
                >
                  Submit input
                </Button>
              )}
              {canUseRework && !isTakeoverInProgress && (
                <Button size="small" type="default" danger onClick={() => setActiveActionPanel('rework')}>Rework</Button>
              )}
              {canStartTakeover && (
                <Button
                  size="small"
                  onClick={() => setTakeoverPanelMode('start')}
                >
                  Human Takeover
                </Button>
              )}
              {canContinueTakeover && (
                <Button
                  size="small"
                  type="primary"
                  onClick={() => setTakeoverPanelMode('continue')}
                >
                  End Takeover
                </Button>
              )}
            </Space>
          )}
        </div>
      </Card>

      <Row gutter={[16, 16]} className="human-gate-main-row">
        <Col xs={24} lg={6} className="human-gate-sidebar-col">
          <div className="human-gate-sidebar-stack">
            <Card title="Node instruction" className="human-gate-node-instruction-card">
              <pre className="human-gate-main-instruction-content">
                {userInstructions || '—'}
              </pre>
            </Card>
          </div>
        </Col>

        <Col xs={24} lg={18} className="human-gate-main-col">
          <Card className="human-gate-main-card" styles={{ body: { padding: 0, height: '100%' } }}>
            {isGateWaitingForAnotherRole ? (
              <div className="human-gate-fill-pane" style={{ display: 'grid', placeItems: 'center', padding: 24 }}>
                <Alert
                  type="error"
                  showIcon
                  message={gateRoleWarningText}
                  description={`Only ${gateAssigneeRoleLabel} can continue this gate.`}
                  style={{ maxWidth: 560 }}
                />
              </div>
            ) : showTakeoverEmptyDiffState ? (
              <div className="human-gate-fill-pane" style={{ display: 'grid', placeItems: 'center', padding: 24 }}>
                <Empty
                  image={Empty.PRESENTED_IMAGE_SIMPLE}
                  description={(
                    <Space direction="vertical" size={6} style={{ maxWidth: 520 }}>
                      <Text strong>Diff is empty for now</Text>
                      <Text type="secondary">
                        Make changes in the remote repository, commit and push them, then click Pull Diff here to load the latest changes.
                      </Text>
                    </Space>
                  )}
                />
              </div>
            ) : (
              <div style={{ height: '100%', minHeight: 0 }}>
                <CodeChangesWorkbench
                  dataSource={gateDataSource}
                  refreshKey={workbenchRefreshKey}
                  showFullTree={false}
                  editMode="buffered"
                  filterPaths={isInput ? editablePaths : null}
                  viewedTracking
                  onViewedChange={handleViewedChange}
                  onSelectPath={setSelectedPath}
                  onBufferChange={handleBufferChange}
                  forms={isInput}
                  decorations={reworkDecorations}
                  contextMenu={canUseRework ? openAddRequestFromContext : undefined}
                  focusPath={focusFilePath || undefined}
                />
              </div>
            )}
          </Card>
        </Col>
      </Row>

      <Modal
        title="Request Rework"
        open={addRequestModalOpen}
        getContainer={portalContainer || document.body}
        onCancel={() => {
          setAddRequestModalOpen(false);
          setRequestDraft(EMPTY_REQUEST_DRAFT);
        }}
        onOk={addReworkRequest}
        okText="Add request"
        okButtonProps={{ disabled: !(requestDraft.instruction || '').trim() }}
      >
        {requestDraft.scope === 'selection' ? (
          <Space direction="vertical" size={10} style={{ width: '100%' }}>
            <Text>Rework will be requested only for the selected code fragment.</Text>
            <pre className="code-block" style={{ margin: 0, maxHeight: 220, overflow: 'auto' }}>{requestDraft.selectedText || '—'}</pre>
            <Input.TextArea
              rows={4}
              value={requestDraft.instruction}
              onChange={(event) => setRequestDraft((prev) => ({ ...prev, instruction: event.target.value }))}
              placeholder="Describe what should be reworked in this fragment"
            />
          </Space>
        ) : (
          <Space direction="vertical" size={10} style={{ width: '100%' }}>
            <Text>Rework will be requested for the whole file.</Text>
            <Input.TextArea
              rows={4}
              value={requestDraft.instruction}
              onChange={(event) => setRequestDraft((prev) => ({ ...prev, instruction: event.target.value }))}
              placeholder="Describe what should be reworked in the file"
            />
          </Space>
        )}
      </Modal>

      <Drawer
        title={activeActionPanel === 'approve' ? 'Approve Project Changes' : 'Request Project Rework'}
        placement="right"
        width={460}
        getContainer={portalContainer || document.body}
        open={activeActionPanel !== null}
        onClose={() => setActiveActionPanel(null)}
      >
        <div className="human-gate-drawer-content">
          <div className="human-gate-drawer-body">
            <div className="human-gate-drawer-hero">
              <Text className="human-gate-drawer-kicker">Current action</Text>
              <Text className="human-gate-drawer-title">
                {activeActionPanel === 'approve'
                  ? 'You are approving this human gate.'
                  : 'You are requesting rework for this human gate.'}
              </Text>
              {activeActionPanel === 'rework' && keepChanges && (
                <Text className="human-gate-drawer-alert is-danger">
                  Attention! All current changes will be committed; next gates will show only requested modifications.
                </Text>
              )}
              {activeActionPanel === 'rework' && !keepChanges && (
                <Text className="human-gate-drawer-alert is-warning">
                  Attention! Changes will be rolled back to the latest checkpoint before rework.
                </Text>
              )}
            </div>

            {activeActionPanel === 'approve' && (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                <Text className="muted">Comment</Text>
                <Input.TextArea
                  rows={4}
                  value={approveComment}
                  onChange={(event) => setApproveComment(event.target.value)}
                />
              </Space>
            )}

            {activeActionPanel === 'rework' && (
              <Space direction="vertical" size={12} style={{ width: '100%' }}>
                {canUseRework && (
                  <>
                    <Text className="muted">Rework requests</Text>
                    {reworkRequests.length === 0 ? (
                      <Text type="secondary">No rework requests added yet.</Text>
                    ) : (
                      <Collapse items={reworkItems} />
                    )}
                  </>
                )}

                <Text className="muted">Instruction</Text>
                <Input.TextArea
                  rows={3}
                  value={reworkInstruction}
                  onChange={(event) => setReworkInstruction(event.target.value)}
                />

                <Text className="muted">Changes handling policy</Text>
                <div style={{ display: 'grid', gap: 6 }}>
                  <Tag color={isDiscardPolicy ? 'orange' : 'blue'} style={{ width: 'fit-content' }}>
                    {isDiscardPolicy ? 'Discard to checkpoint' : 'Keep changes'}
                  </Tag>
                  <Switch
                    checked={keepChanges}
                    onChange={handleKeepChangesToggle}
                    disabled={submitting !== null}
                    checkedChildren="Keep"
                    unCheckedChildren="Discard"
                    style={{ width: 'fit-content' }}
                  />
                  {reworkDiscardBlocked && (
                    <Text type="danger">{reworkDiscardBlockedReason}</Text>
                  )}
                  {!reworkDiscardBlocked && isDiscardPolicy && (
                    <Text type="warning">{DISCARD_DESTRUCTIVE_WARNING}</Text>
                  )}
                </div>

                <Text className="muted">Session policy</Text>
                {showSessionPolicySelector ? (
                  <Select
                    value={reworkSessionPolicy}
                    onChange={setReworkSessionPolicy}
                    disabled={submitting !== null}
                    options={[
                      { value: 'resume_previous_session', label: 'Resume Previous Session' },
                      { value: 'new_session', label: 'Start New Session' },
                    ]}
                  />
                ) : (
                  <div style={{ display: 'grid', gap: 6 }}>
                    <Tag style={{ width: 'fit-content' }}>
                      {effectiveSessionPolicy === 'new_session' ? 'Start New Session' : 'Resume Previous Session'}
                    </Tag>
                    {keepChanges && isSharedRunSessionMode && (
                      <Text type="secondary">Session mode is fixed at run level.</Text>
                    )}
                  </div>
                )}

                <Text className="muted">Comment</Text>
                <Input.TextArea
                  rows={2}
                  value={reworkComment}
                  onChange={(event) => setReworkComment(event.target.value)}
                />
              </Space>
            )}
          </div>

          <div className="human-gate-drawer-footer">
            {activeActionPanel === 'approve' && (
              <Button
                type="primary"
                onClick={async () => {
                  const ok = await approve();
                  if (!ok) return;
                  setActiveActionPanel(null);
                }}
                loading={submitting === 'approve'}
              >
                Approve
              </Button>
            )}
            {activeActionPanel === 'rework' && (
              <Button
                type="default"
                onClick={async () => {
                  const ok = await requestRework();
                  if (!ok) return;
                  setActiveActionPanel(null);
                }}
                loading={submitting === 'rework'}
                disabled={!canSubmitRework}
              >
                Request rework
              </Button>
            )}
          </div>
        </div>
      </Drawer>

      <Drawer
        title={takeoverPanelConfig?.drawerTitle || 'Human Takeover'}
        placement="right"
        width={460}
        getContainer={portalContainer || document.body}
        open={takeoverPanelMode !== null}
        onClose={() => setTakeoverPanelMode(null)}
      >
        <div className="human-gate-drawer-content">
          <div className="human-gate-drawer-body">
            <div className="human-gate-drawer-hero">
              <Text className="human-gate-drawer-kicker">{takeoverPanelConfig?.kicker || 'Current action'}</Text>
              <Text className="human-gate-drawer-title">{takeoverPanelConfig?.title || 'Human takeover action'}</Text>
              {takeoverPanelConfig?.description && (
                <Text className="human-gate-drawer-copy">{takeoverPanelConfig.description}</Text>
              )}
              {takeoverPanelConfig?.followUp && (
                <Text className="human-gate-drawer-copy">{takeoverPanelConfig.followUp}</Text>
              )}
            </div>

            <Space direction="vertical" size={12} style={{ width: '100%' }}>
              {takeoverPayload.takeover_branch && (
                <>
                  <Text className="muted">Takeover branch</Text>
                  <Tag className="mono" style={{ width: 'fit-content' }}>{takeoverPayload.takeover_branch}</Tag>
                </>
              )}

              {(takeoverPayload.takeover_base_head_sha || takeoverReview.baseHeadSha) && (
                <>
                  <Text className="muted">Base HEAD</Text>
                  <Tag className="mono" style={{ width: 'fit-content' }}>
                    {shortSha(takeoverPayload.takeover_base_head_sha || takeoverReview.baseHeadSha)}
                  </Tag>
                </>
              )}

              {takeoverPanelConfig?.showExpectedRemoteHeadSha && (
                <>
                  <Text className="muted">Expected remote HEAD SHA</Text>
                  <Input
                    value={takeoverExpectedRemoteHeadSha}
                    onChange={(event) => setTakeoverExpectedRemoteHeadSha(event.target.value)}
                    placeholder={takeoverReview.headSha || 'Optional verification SHA'}
                  />
                  <Text type="secondary">
                    Optional. Use this to verify that the remote branch still points to the commit you reviewed.
                  </Text>
                </>
              )}

              <Text className="muted">Comment</Text>
              <Input.TextArea
                value={takeoverComment}
                onChange={(event) => setTakeoverComment(event.target.value)}
                placeholder="Comment for takeover audit trail"
                autoSize={{ minRows: 2, maxRows: 4 }}
              />
            </Space>
          </div>

          <div className="human-gate-drawer-footer">
            <Button
              type="primary"
              onClick={async () => {
                const ok = takeoverPanelMode === 'continue'
                  ? await continueTakeover()
                  : await startTakeover();
                if (!ok) {
                  return;
                }
                setTakeoverPanelMode(null);
              }}
              loading={submitting === takeoverPanelConfig?.submitAction}
            >
              {takeoverPanelConfig?.submitText || 'Confirm'}
            </Button>
          </div>
        </div>
      </Drawer>

      <Drawer
        title="Ask agent"
        placement="right"
        width={480}
        getContainer={portalContainer || document.body}
        open={chatOpen}
        onClose={() => setChatOpen(false)}
        styles={{ body: { display: 'flex', flexDirection: 'column', padding: 0, height: '100%' } }}
      >
        <div style={{ flex: 1, overflowY: 'auto', padding: '16px 16px 0' }}>
          {chatHistory.length === 0 && !chatLoading && (
            <Text type="secondary">Ask any question about the changes made by the agent.</Text>
          )}
          {chatHistory.map((msg) => (
            <div
              key={msg.id}
              style={{
                marginBottom: 12,
                display: 'flex',
                flexDirection: 'column',
                alignItems: msg.role === 'user' ? 'flex-end' : 'flex-start',
              }}
            >
              <div
                style={{
                  maxWidth: '85%',
                  padding: '8px 12px',
                  borderRadius: 8,
                  background: msg.role === 'user' ? 'var(--primary)' : 'var(--surface-2)',
                  color: msg.role === 'user' ? 'var(--btn-primary-text)' : 'var(--text)',
                  whiteSpace: 'pre-wrap',
                  wordBreak: 'break-word',
                  fontSize: 13,
                }}
              >
                {msg.content}
              </div>
            </div>
          ))}
          {chatLoading && (
            <div style={{ marginBottom: 12 }}>
              <Text type="secondary" style={{ fontSize: 12 }}>Agent is thinking…</Text>
            </div>
          )}
          <div ref={chatBottomRef} />
        </div>
        <div style={{ padding: 12, borderTop: '1px solid var(--border)' }}>
          <Input.TextArea
            rows={3}
            value={chatInput}
            onChange={(e) => setChatInput(e.target.value)}
            placeholder="Ask about the changes…"
            disabled={chatLoading}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
                e.preventDefault();
                sendChatMessage();
              }
            }}
            style={{ marginBottom: 8 }}
          />
          <Button
            type="primary"
            icon={<SendOutlined />}
            onClick={sendChatMessage}
            loading={chatLoading}
            disabled={!chatInput.trim()}
            block
          >
            Send
          </Button>
        </div>
      </Drawer>
      </div>
    </ConfigProvider>
  );
}
