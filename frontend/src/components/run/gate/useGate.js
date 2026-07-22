import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Modal } from 'antd';
import { message } from '../../../ui/notifications.js';
import { isHumanForm, validateHumanForm } from '../../HumanFormViewer.jsx';
import { createGateCodeDataSource } from '../../code/gateCodeDataSource.js';
import { matchesAnyEditablePath, matchesEditablePath } from '../../../utils/codeReview.js';
import { apiRequest } from '../../../api/request.js';
import { useAuth } from '../../../auth/AuthContext.jsx';
import { isPlatformOperator } from '../../../auth/roleModel.js';
import {
  TAKEOVER_PANEL_CONFIG,
  EMPTY_REQUEST_DRAFT,
  formatGateAssigneeRoleLabel,
  isNoNewTakeoverCommitsConflict,
  takeoverModeLabel,
  artifactEditablePath,
  composeReworkInstruction,
  resolveReworkDiscardBlockedReason,
  firstActionPath,
  resolveProducedArtifactFocus,
} from './gateUtils.js';

// Хук со ВСЕЙ state-логикой гейта (загрузка run/gate/changes, submit/approve/rework/takeover/chat,
// буфер правок, rework-запросы, derived-флаги). Перенос 1:1 из HumanGatePanel.jsx — поведение
// сохранено. Панель потребляет возвращённый объект; чисто-DOM вещи (portalContainer/fullscreen,
// JSX-мемоизации вроде reworkItems) остаются в компоненте.
export function useGate({ runId, gateId, onResolved }) {
  const { user, loading: authLoading } = useAuth();

  const [run, setRun] = useState(null);
  const [gate, setGate] = useState(null);
  const [changes, setChanges] = useState([]);
  const [runScopeChanges, setRunScopeChanges] = useState([]);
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
  const [takeoverStartMode, setTakeoverStartMode] = useState('local');
  const [submitting, setSubmitting] = useState(null);

  const [activeActionPanel, setActiveActionPanel] = useState(null);
  const [chatOpen, setChatOpen] = useState(false);
  const [chatHistory, setChatHistory] = useState([]);
  const [chatInput, setChatInput] = useState('');
  const [chatModel, setChatModel] = useState('');
  const [chatModelOptions, setChatModelOptions] = useState([]);
  const [chatSession, setChatSession] = useState('');
  const [chatSessionOptions, setChatSessionOptions] = useState([]);
  const [chatLoading, setChatLoading] = useState(false);
  const [chatCapacityNotice, setChatCapacityNotice] = useState('');
  const chatBottomRef = useRef(null);
  const [reworkRequests, setReworkRequests] = useState([]);
  const [addRequestModalOpen, setAddRequestModalOpen] = useState(false);
  const [requestDraft, setRequestDraft] = useState(EMPTY_REQUEST_DRAFT);
  const [keepChanges, setKeepChanges] = useState(true);
  const [reworkSessionPolicy, setReworkSessionPolicy] = useState('new_session');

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
  const activeTakeoverMode = String(takeoverPayload.takeover_mode || '').trim() || 'ide';
  const activeTakeoverModeLabel = takeoverModeLabel(activeTakeoverMode);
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

  // «Ждём действия пользователя» = ОБЯЗАТЕЛЬНЫЕ (required) editable-артефакты, а не все, что можно
  // редактировать. Только их подсвечиваем и авто-открываем — редактируемое-но-опциональное не
  // считается ожидающим действия.
  const requiredPaths = useMemo(
    () => editableArtifacts
      .filter((artifact) => artifact && artifact.required)
      .map((artifact) => artifactEditablePath(artifact))
      .filter(Boolean),
    [editableArtifacts],
  );

  const producedArtifactFocus = useMemo(
    () => resolveProducedArtifactFocus({
      run,
      gate,
      changes,
      runScopeChanges,
    }),
    [changes, gate, run, runScopeChanges],
  );

  // Дефолтный файл при открытии гейта:
  // human_input сохраняет приоритет обязательных editable-артефактов; human_approval сначала
  // открывает первый declared produced artifact текущей gate-ноды, если он реально есть в payload.
  const defaultFocusPath = useMemo(() => {
    if (isInput) {
      return firstActionPath(changes, requiredPaths)
        || requiredPaths[0]
        || focusFilePath
        || editablePaths[0]
        || firstActionPath(changes, editablePaths);
    }
    return producedArtifactFocus?.path || focusFilePath || '';
  }, [changes, requiredPaths, focusFilePath, editablePaths, isInput, producedArtifactFocus]);

  const defaultWorkbenchPanel = useMemo(() => {
    if (isInput) {
      return 'changes';
    }
    return producedArtifactFocus?.panel || 'auto';
  }, [isInput, producedArtifactFocus]);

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
  const hasRunScopeChanges = (runScopeChanges || []).some((item) => item?.path);
  const showTakeoverEmptyDiffState = isTakeoverInProgress
    && filteredChanges.length === 0
    && !hasRunScopeChanges;

  const viewedCount = viewedFiles.size;
  const totalFiles = viewedTotal;

  // Data source, привязывающий общий workbench к эндпоинтам гейта. Пересобираем по gateId и
  // (для takeover-диффа) review head SHA. Бамп workbenchRefreshKey заставляет workbench
  // перечитать changes/diff после ручного refresh().
  const gateDataSource = useMemo(
    () => createGateCodeDataSource(gateId, {
      reviewHeadSha: isTakeoverInProgress ? takeoverReview.headSha : undefined,
      runId,
      artifacts: editableArtifacts.map((artifact) => ({
        key: artifact.artifact_key,
        path: artifactEditablePath(artifact),
      })).filter((artifact) => artifact.path),
    }),
    [editableArtifacts, gateId, isTakeoverInProgress, takeoverReview.headSha, runId],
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
        setRunScopeChanges([]);
        setSummary({ files_changed: 0, added_lines: 0, removed_lines: 0, status_label: '—' });
        setTakeoverReview({ baseHeadSha: '', headSha: '' });
        setSelectedPath('');
        setFocusFilePath('');
        return;
      }
      const changesData = await apiRequest(`/gates/${gateId}/changes`);
      setChanges(changesData.git_changes || []);
      setRunScopeChanges(changesData.run_scope_changes || []);
      setSummary(changesData.git_summary || { files_changed: 0, added_lines: 0, removed_lines: 0, status_label: '—' });
      setTakeoverReview({
        baseHeadSha: changesData.review_base_head_sha || '',
        headSha: changesData.review_head_sha || '',
      });
      setFocusFilePath(changesData.focus_file_path || '');
      // Гейт не поллит — заставляем workbench перечитать changes/diff после ручного refresh().
      setWorkbenchRefreshKey((prev) => prev + 1);
    } catch (err) {
      message.errorFrom(err, 'Failed to load gate');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    refresh();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, gateId]);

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
    setTakeoverStartMode('local');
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

  const loadChatModels = async (sessionId = '') => {
    const suffix = sessionId ? `?session_id=${encodeURIComponent(sessionId)}` : '';
    const data = await apiRequest(`/gates/${gateId}/chat/models${suffix}`);
    const modelOptions = Array.isArray(data?.available_models) ? data.available_models : [];
    const sessionOptions = Array.isArray(data?.available_sessions) ? data.available_sessions : [];
    const currentModelId = data?.current_model_id || '';
    const currentSessionId = data?.current_session_id || sessionId || '';

    setChatModelOptions(modelOptions);
    setChatSessionOptions(sessionOptions);
    if (currentSessionId) {
      setChatSession(currentSessionId);
    }
    if (currentModelId) {
      setChatModel((prev) => prev || currentModelId);
    }
  };

  const openChat = async () => {
    setChatOpen(true);
    if (!gateId) {
      return;
    }
    if (chatHistory.length === 0) {
      try {
        const data = await apiRequest(`/gates/${gateId}/chat`);
        setChatHistory(data || []);
      } catch {
        // ignore, start with empty history
      }
    }
    try {
      await loadChatModels();
    } catch {
      setChatModelOptions([]);
      setChatSessionOptions([]);
    }
  };

  const changeChatSession = async (sessionId) => {
    const nextSessionId = sessionId || '';
    setChatSession(nextSessionId);
    setChatModel('');
    if (!gateId || !nextSessionId) {
      return;
    }
    try {
      await loadChatModels(nextSessionId);
    } catch {
      setChatModelOptions([]);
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
    const tmpId = `tmp-${Date.now()}`;
    setChatInput('');
    setChatCapacityNotice('');
    setChatLoading(true);
    setChatHistory((prev) => [...prev, { id: tmpId, role: 'user', content: question }]);
    try {
      const data = await apiRequest(`/gates/${gateId}/ask`, {
        method: 'POST',
        body: JSON.stringify({
          question,
          ...(chatModel ? { model: chatModel } : {}),
          ...(chatSession ? { session_id: chatSession } : {}),
        }),
      });
      setChatCapacityNotice('');
      setChatHistory((prev) => [...prev, { id: `tmp-agent-${Date.now()}`, role: 'agent', content: data.answer }]);
    } catch (err) {
      if (String(err?.message || '').includes('ACP_CAPACITY_UNAVAILABLE')) {
        setChatHistory((prev) => prev.filter((m) => m.id !== tmpId));
        setChatInput(question);
        setChatCapacityNotice('Agent is busy. Try again in a few seconds.');
        message.warning('Agent is busy. Try again in a few seconds.');
        return;
      }
      message.errorFrom(err, 'Failed to get answer');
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
      message.errorFrom(err, 'Failed to approve gate');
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
      message.errorFrom(err, 'Failed to request rework');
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

  // Артефакт считается изменённым, если в буфере есть контент, отличный от исходного.
  const isArtifactChanged = useCallback((artifact) => {
    const content = bufferContentForArtifact(artifact);
    return content !== undefined && content !== (artifact.content || '');
  }, [bufferContentForArtifact]);

  const submitInput = async () => {
    if (!gate) return;
    // У гейта вообще нет редактируемых артефактов → редактировать/отправлять нечего. Частая причина —
    // input-нода не объявила артефакты как modifiable в execution_context (или они не сматериализовались).
    // Файлы в списке всё равно можно править (buffered), но submit их не учитывает — поясняем явно.
    if (editableArtifacts.length === 0) {
      message.warning('У этого гейта нет редактируемых артефактов. Проверь input-ноду: артефакты в execution_context должны быть modifiable: true и производиться исходной нодой.');
      return;
    }
    const changedArtifacts = editableArtifacts
      .filter(isArtifactChanged)
      .map((artifact) => ({ artifact, content: bufferContentForArtifact(artifact) }));

    // Pre-submit guard: обязательные (required) артефакты, которые ещё не изменены. Показываем
    // явно, ЧТО нужно отредактировать, вместо сырого 422 «Required human_input artifact was not
    // modified» от бэкенда.
    const unmodifiedRequired = editableArtifacts.filter(
      (artifact) => artifact && artifact.required && !isArtifactChanged(artifact),
    );
    if (unmodifiedRequired.length > 0) {
      const names = unmodifiedRequired.map((artifact) => artifact.path).join(', ');
      message.warning(`Перед отправкой нужно изменить обязательные файлы: ${names}`);
      return;
    }
    if (changedArtifacts.length === 0) {
      message.warning('Нет изменённых артефактов для отправки');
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
      message.errorFrom(err, 'Failed to submit input');
      await refresh();
    } finally {
      setSubmitting(null);
    }
  };

  const startTakeover = async (mode = takeoverStartMode) => {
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
          takeover_mode: mode,
        }),
      });
      message.success('Human takeover started');
      setTakeoverPanelMode(null);
      await refresh();
      return true;
    } catch (err) {
      message.errorFrom(err, 'Failed to start takeover');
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
      message.errorFrom(err, 'Failed to continue flow');
      await refresh();
      return false;
    } finally {
      setSubmitting(null);
    }
  };

  return {
    // данные
    run,
    gate,
    changes,
    runScopeChanges,
    summary,
    takeoverReview,
    focusFilePath,
    defaultFocusPath,
    defaultWorkbenchPanel,
    loading,
    // производные
    isInput,
    isApproval,
    canUseRework,
    isTakeoverInProgress,
    canStartTakeover,
    canContinueTakeover,
    isGateWaitingForAnotherRole,
    gateRoleWarningText,
    gateAssigneeRoleLabel,
    editableArtifacts,
    editablePaths,
    requiredPaths,
    viewedCount,
    totalFiles,
    showTakeoverEmptyDiffState,
    effectiveKeepChanges,
    reworkMode,
    effectiveSessionPolicy,
    canSubmitRework,
    showSessionPolicySelector,
    isIsolatedAttemptSessionMode,
    isSharedRunSessionMode,
    reworkDiscardBlocked,
    reworkDiscardBlockedReason,
    forceKeepChanges,
    userInstructions,
    takeoverPayload,
    activeTakeoverMode,
    activeTakeoverModeLabel,
    takeoverPanelConfig,
    takeoverStartMode,
    setTakeoverStartMode,
    selectedIsEditable,
    reworkDecorations,
    // workbench
    dataSource: gateDataSource,
    workbenchRefreshKey,
    viewedFiles,
    selectedPath,
    setSelectedPath,
    handleViewedChange,
    handleBufferChange,
    // действия
    refresh,
    approve,
    requestRework,
    submitInput,
    startTakeover,
    continueTakeover,
    // rework-стейт
    reworkRequests,
    addReworkRequest,
    removeReworkRequest,
    requestDraft,
    setRequestDraft,
    addRequestModalOpen,
    setAddRequestModalOpen,
    openAddRequestFromContext,
    // формы
    approveComment,
    setApproveComment,
    reworkComment,
    setReworkComment,
    reworkInstruction,
    setReworkInstruction,
    keepChanges,
    handleKeepChangesToggle,
    reworkSessionPolicy,
    setReworkSessionPolicy,
    // takeover-стейт
    takeoverComment,
    setTakeoverComment,
    takeoverExpectedRemoteHeadSha,
    setTakeoverExpectedRemoteHeadSha,
    takeoverPanelMode,
    setTakeoverPanelMode,
    // chat
    chatOpen,
    setChatOpen,
    chatHistory,
    chatInput,
    setChatInput,
    chatModel,
    setChatModel,
    chatModelOptions,
    chatSession,
    setChatSession,
    changeChatSession,
    chatSessionOptions,
    chatLoading,
    chatCapacityNotice,
    openChat,
    sendChatMessage,
    chatBottomRef,
    // submitting
    submitting,
    // action-panel
    activeActionPanel,
    setActiveActionPanel,
  };
}
