/**
 * Перенос frontend/src/utils/errorMessages.js: маппинг серверных ошибок в человекочитаемые
 * сообщения. 384 строки в источнике; контракт 1:1. Сообщения — ключи i18n (errors.*),
 * разрешаются в момент вызова toRussianError.
 */

import { i18n } from '@shared/i18n';

const DEFAULT_FALLBACK_KEY = 'errors.defaultFallback';

type RuleReplacer = (...groups: string[]) => string;
type Rule = { re: RegExp; msg: string | RuleReplacer };

const RULES: Rule[] = [
  {
    re: /^(?:validation_error: )?file too large: (.+) \(max (\d+) KiB\)$/is,
    msg: (_, path, max) => i18n.t('errors.skillFileTooLarge', { path, max }),
  },
  {
    re: /^(?:validation_error: )?multirepository project path must use alias:path: (.+)$/is,
    msg: (_, path) => i18n.t('flowEditor.valMultiRepoAliasRequired', { path }),
  },
  { re: /resource_version mismatch for publish/i, msg: 'errors.resourceVersionMismatchPublish' },
  { re: /resource_version mismatch for draft/i, msg: 'errors.resourceVersionMismatchDraft' },
  { re: /Request body is required/i, msg: 'errors.requestBodyRequired' },
  { re: /Authenticated user is required/i, msg: 'errors.authenticatedUserRequired' },
  { re: /Unsupported coding_agent: (.+)/i, msg: (_, agent) => i18n.t('errors.unsupportedCodingAgent', { agent }) },
  { re: /TEMPLATE_VAR_UNRESOLVED/i, msg: 'errors.templateVarUnresolved' },
  { re: /Instruction template variable is unresolved/i, msg: 'errors.templateVarUnresolved' },
  { re: /TEMPLATE_SYNTAX_ERROR/i, msg: 'errors.templateSyntaxError' },
  { re: /Instruction template syntax error/i, msg: 'errors.templateSyntaxError' },

  { re: /title is required/i, msg: 'errors.titleRequired' },
  { re: /coding_agent is required/i, msg: 'errors.codingAgentRequired' },
  { re: /Frontmatter is required for publish/i, msg: 'errors.frontmatterRequiredForPublish' },
  { re: /Frontmatter block must (?:start|end) with '---'/i, msg: 'errors.frontmatterDelimiters' },
  { re: /Frontmatter must be a YAML object/i, msg: 'errors.frontmatterMapping' },
  {
    re: /(?:Invalid flow_yaml|Failed to parse frontmatter YAML): document exceeds the limit of (\d+) code points$/i,
    msg: (_, max) => i18n.t('errors.yamlDocumentTooLarge', { max }),
  },
  {
    re: /Failed to parse frontmatter YAML: line (\d+), column (\d+)$/i,
    msg: (_, line, column) => i18n.t('errors.invalidFrontmatterYamlAt', { line, column }),
  },
  { re: /Failed to parse frontmatter YAML:/i, msg: 'errors.invalidFrontmatterYaml' },
  {
    re: /Frontmatter field '(.+)' is required for coding_agent (.+)/i,
    msg: (_, field, agent) => i18n.t('errors.frontmatterFieldRequired', { field, agent }),
  },
  { re: /Frontmatter field '(.+)' must not be blank/i, msg: (_, field) => i18n.t('errors.frontmatterFieldNotBlank', { field }) },
  { re: /Frontmatter field '(.+)' must not be empty/i, msg: (_, field) => i18n.t('errors.frontmatterFieldNotEmpty', { field }) },
  { re: /files are required/i, msg: 'errors.skillFilesRequired' },
  { re: /file item is required$/i, msg: 'errors.skillFileItemRequired' },
  { re: /package must contain exactly one SKILL\.md/i, msg: 'errors.skillPackageSingleSkillMd' },
  { re: /duplicate file path: (.+)/i, msg: (_, path) => i18n.t('errors.duplicateFilePath', { path }) },
  { re: /name is required/i, msg: 'errors.nameRequired' },
  { re: /description is required/i, msg: 'errors.descriptionRequired' },
  {
    re: /^(?:validation_error: )?(flow_yaml\.(?:title|description)|name|description|file path) must be at most (\d+) characters$/i,
    msg: (_, field, max) => i18n.t('errors.fieldMaxLength', { field, max }),
  },
  { re: /skill_id is required/i, msg: 'errors.skillIdRequired' },
  { re: /skill_id has invalid format/i, msg: 'errors.skillIdInvalidFormat' },
  { re: /Path skillId does not match request skill_id/i, msg: 'errors.skillIdPathMismatch' },
  { re: /Skill not found: (.+)/i, msg: (_, id) => i18n.t('errors.skillNotFound', { id }) },
  { re: /Skill version not found: (.+)/i, msg: (_, id) => i18n.t('errors.skillVersionNotFound', { id }) },

  { re: /flow_yaml is required/i, msg: 'errors.flowYamlRequired' },
  { re: /flow_id is required/i, msg: 'errors.flowIdRequired' },
  { re: /flow_id has invalid format/i, msg: 'errors.flowIdInvalidFormat' },
  { re: /Path flowId does not match request flow_id/i, msg: 'errors.flowIdPathMismatch' },
  { re: /flow id is required in flow_yaml/i, msg: 'errors.flowYamlMustContainId' },
  { re: /flow_yaml id does not match path flowId/i, msg: 'errors.flowYamlIdMismatch' },
  { re: /title is required in flow_yaml/i, msg: 'errors.flowYamlMustContainTitle' },
  { re: /status is required in flow_yaml/i, msg: 'errors.flowYamlMustContainStatus' },
  { re: /start_node_id is required in flow_yaml/i, msg: 'errors.flowYamlMustContainStartNodeId' },
  { re: /coding_agent is required in flow_yaml/i, msg: 'errors.flowYamlMustContainCodingAgent' },
  { re: /flow_yaml status must be published for publish/i, msg: 'errors.flowYamlStatusMustBePublished' },
  { re: /flow_yaml status must be draft for save/i, msg: 'errors.flowYamlStatusMustBeDraft' },
  { re: /Referenced skills not published: (.+)/i, msg: (_, refs) => i18n.t('errors.referencedSkillsNotPublished', { refs }) },
  { re: /Referenced skills are deprecated: (.+)/i, msg: (_, refs) => i18n.t('errors.referencedSkillsDeprecated', { refs }) },
  { re: /Referenced skills mismatch coding_agent: (.+)/i, msg: (_, refs) => i18n.t('errors.referencedSkillsAgentMismatch', { refs }) },
  { re: /Flow is deprecated and cannot be launched: (.+)/i, msg: (_, ref) => i18n.t('errors.flowDeprecatedCannotLaunch', { ref }) },
  { re: /Flow not found: (.+)/i, msg: (_, id) => i18n.t('errors.flowNotFound', { id }) },
  { re: /Flow version not found: (.+)/i, msg: (_, id) => i18n.t('errors.flowVersionNotFound', { id }) },
  { re: /(?:Flow|Skill|Subagent) draft is locked after publication request$/i, msg: 'catalog.editingLocked' },
  { re: /flow_yaml must contain a flow object/i, msg: 'flowEditor.yamlInvalidMapping' },
  {
    re: /Invalid flow_yaml: line (\d+), column (\d+)$/i,
    msg: (_, line, column) => i18n.t('errors.invalidFlowYamlAt', { line, column }),
  },
  { re: /Invalid flow_yaml:/i, msg: 'errors.invalidFlowYaml' },
  { re: /Unable to parse flow_yaml:/i, msg: 'errors.flowYamlParseFailed' },
  {
    re: /Flow coding_agent does not match runtime settings: flow=(.+), runtime=(.+)/i,
    msg: (_, flowAgent, runtimeAgent) => i18n.t('errors.flowAgentRuntimeMismatch', { flowAgent, runtimeAgent }),
  },
  { re: /Invalid version: (.+)/i, msg: (_, version) => i18n.t('errors.invalidVersion', { version }) },
  { re: /Unsupported node type or kind/i, msg: 'errors.unsupportedNodeTypeOrKind' },
  { re: /Flow model is required/i, msg: 'errors.flowModelRequired' },
  { re: /Flow has no nodes/i, msg: 'errors.flowHasNoNodes' },
  { re: /Node id is required/i, msg: 'errors.nodeIdRequired' },
  { re: /Duplicate node id: (.+)/i, msg: (_, id) => i18n.t('errors.duplicateNodeId', { id }) },
  { re: /start_node_id does not exist: (.+)/i, msg: (_, id) => i18n.t('errors.startNodeIdNotExist', { id }) },
  { re: /Unreachable node: (.+)/i, msg: (_, id) => i18n.t('errors.unreachableNode', { id }) },
  { re: /Node type is required: (.+)/i, msg: (_, id) => i18n.t('errors.nodeTypeRequired', { id }) },
  { re: /node_kind is required: (.+)/i, msg: (_, id) => i18n.t('errors.nodeKindRequired', { id }) },
  { re: /Unsupported node_kind for executor: (.+)/i, msg: (_, id) => i18n.t('errors.unsupportedNodeKindForExecutor', { id }) },
  { re: /Unsupported node_kind for gate: (.+)/i, msg: (_, id) => i18n.t('errors.unsupportedNodeKindForGate', { id }) },
  { re: /Unsupported node type: (.+)/i, msg: (_, id) => i18n.t('errors.unsupportedNodeType', { id }) },
  { re: /execution_context is required: (.+)/i, msg: (_, id) => i18n.t('errors.executionContextRequired', { id }) },
  { re: /execution_context entry is required: (.+)/i, msg: (_, id) => i18n.t('errors.executionContextEntryRequired', { id }) },
  { re: /execution_context type is required: (.+)/i, msg: (_, id) => i18n.t('errors.executionContextTypeRequired', { id }) },
  { re: /Unsupported execution_context type: (.+)/i, msg: (_, id) => i18n.t('errors.unsupportedExecutionContextType', { id }) },
  { re: /execution_context required flag is missing: (.+)/i, msg: (_, id) => i18n.t('errors.executionContextRequiredFlagMissing', { id }) },
  { re: /human_input execution_context modifiable flag is missing: (.+)/i, msg: (_, id) => i18n.t('errors.humanInputModifiableFlagMissing', { id }) },
  { re: /produced_artifacts modifiable=true is not supported for ai\/command nodes: (.+)/i, msg: (_, id) => i18n.t('errors.producedArtifactsModifiableUnsupported', { id }) },
  { re: /user_request must not define path: (.+)/i, msg: (_, id) => i18n.t('errors.userRequestMustNotDefinePath', { id }) },
  { re: /execution_context path is required: (.+)/i, msg: (_, id) => i18n.t('errors.executionContextPathRequired', { id }) },
  { re: /produced_artifacts entry is required: (.+)/i, msg: (_, id) => i18n.t('errors.producedArtifactsEntryRequired', { id }) },
  { re: /produced_artifacts required flag is missing: (.+)/i, msg: (_, id) => i18n.t('errors.producedArtifactsRequiredFlagMissing', { id }) },
  { re: /produced_artifacts path is required: (.+)/i, msg: (_, id) => i18n.t('errors.producedArtifactsPathRequired', { id }) },
  { re: /expected_mutations entry is required: (.+)/i, msg: (_, id) => i18n.t('errors.expectedMutationsEntryRequired', { id }) },
  { re: /expected_mutations required flag is missing: (.+)/i, msg: (_, id) => i18n.t('errors.expectedMutationsRequiredFlagMissing', { id }) },
  { re: /expected_mutations path is required: (.+)/i, msg: (_, id) => i18n.t('errors.expectedMutationsPathRequired', { id }) },
  { re: /expected_mutations only supports project scope: (.+)/i, msg: (_, id) => i18n.t('errors.expectedMutationsProjectScopeOnly', { id }) },
  { re: /expected_mutations node_id is only allowed for glob paths: (.+)/i, msg: (_, id) => i18n.t('errors.expectedMutationsNodeIdGlobOnly', { id }) },
  { re: /skill_refs only allowed for AI nodes: (.+)/i, msg: (_, id) => i18n.t('errors.skillRefsAiNodesOnly', { id }) },
  { re: /subagent_refs only allowed for AI nodes: (.+)/i, msg: (_, id) => i18n.t('errors.subagentRefsAiNodesOnly', { id }) },
  { re: /Start AI node requires instruction: (.+)/i, msg: (_, id) => i18n.t('errors.startAiNodeRequiresInstruction', { id }) },
  { re: /Executor node requires on_success: (.+)/i, msg: (_, id) => i18n.t('errors.executorNodeRequiresOnSuccess', { id }) },
  { re: /human_input gate requires on_submit: (.+)/i, msg: (_, id) => i18n.t('errors.humanInputGateRequiresOnSubmit', { id }) },
  { re: /human_input gate requires on_rework: (.+)/i, msg: (_, id) => i18n.t('errors.humanInputGateRequiresOnRework', { id }) },
  { re: /human_input requires on_rework: (.+)/i, msg: (_, id) => i18n.t('errors.humanInputRequiresOnRework', { id }) },
  {
    re: /human_input requires at least one execution_context artifact_ref with modifiable=true from predecessor nodes: (.+)/i,
    msg: (_, detail) => i18n.t('errors.humanInputRequiresModifiableArtifactRef', { detail }),
  },
  {
    re: /human_input produced_artifacts missing required artifact from execution_context modifiable set: (.+)/i,
    msg: (_, detail) => i18n.t('errors.humanInputProducedArtifactsMissing', { detail }),
  },
  {
    re: /human_input produced_artifacts extra artifact not found in execution_context modifiable set: (.+)/i,
    msg: (_, detail) => i18n.t('errors.humanInputProducedArtifactsExtra', { detail }),
  },
  {
    re: /human_input produced_artifacts collision in execution_context modifiable artifacts: (.+)/i,
    msg: (_, detail) => i18n.t('errors.humanInputProducedArtifactsCollision', { detail }),
  },
  { re: /human_approval gate requires on_approve: (.+)/i, msg: (_, id) => i18n.t('errors.humanApprovalGateRequiresOnApprove', { id }) },
  { re: /human_approval gate requires on_rework: (.+)/i, msg: (_, id) => i18n.t('errors.humanApprovalGateRequiresOnRework', { id }) },
  { re: /retry_policy must be an object for AI node: (.+)/i, msg: (_, id) => i18n.t('errors.retryPolicyMustBeObject', { id }) },
  { re: /retry_policy\.attempts must be >= 1 for AI node: (.+)/i, msg: (_, id) => i18n.t('errors.retryPolicyAttemptsMinOne', { id }) },
  { re: /retry_policy\.on_errors must be a non-empty array for AI node: (.+)/i, msg: (_, id) => i18n.t('errors.retryPolicyOnErrorsNonEmptyArray', { id }) },
  { re: /retry_policy\.on_errors\[\d+\] must be a non-empty string for AI node: (.+)/i, msg: (_, id) => i18n.t('errors.retryPolicyOnErrorsEmptyValue', { id }) },
  { re: /CHECKPOINT_NOT_FOUND_FOR_REWORK:(.+)/i, msg: (_, detail) => i18n.t('errors.checkpointNotFoundForRework', { detail }) },
  { re: /REWORK_RESET_FAILED:(.+)/i, msg: (_, detail) => i18n.t('errors.reworkResetFailed', { detail }) },
  { re: /Invalid transition target for (.+) on node: (.+)/i, msg: (_, route, id) => i18n.t('errors.invalidTransition', { route, id }) },
  {
    re: /Transition target not found for (.+) on node: (.+) -> (.+)/i,
    msg: (_, route, id, target) => i18n.t('errors.transitionTargetNotFound', { route, id, target }),
  },

  // Остатки сообщений FlowValidator/RepositoryAlias — на ключи клиентского валидатора flowEditor.val*.
  { re: /start_node_id is required$/i, msg: 'flowEditor.valStartNodeNotSet' },
  { re: /failure_node_id is required( in flow_yaml)?$/i, msg: 'flowEditor.valFailureNodeNotSet' },
  { re: /failure_node_id does not exist: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valFailureNodeNotFound', { id }) },
  { re: /failure_node_id must reference a terminal node: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valFailureNodeTerminal', { id }) },
  { re: /single-repository project path must not use alias:path: (.+)/i, msg: (_, path) => i18n.t('flowEditor.valSingleRepoNoAliasPath', { path }) },
  { re: /repository alias is required/i, msg: 'flowEditor.valRepoAliasRequired' },
  { re: /repository alias must be a safe folder name: (.+)/i, msg: (_, alias) => i18n.t('flowEditor.valRepoAliasUnsafe', { alias }) },
  { re: /repository alias is reserved: (.+)/i, msg: (_, alias) => i18n.t('flowEditor.valRepoAliasReserved', { alias }) },
  { re: /project path is required: (.+)/i, msg: (_, path) => i18n.t('flowEditor.valProjectPathRequired', { path }) },
  { re: /project path must be relative and stay inside repository: (.+)/i, msg: (_, path) => i18n.t('flowEditor.valProjectPathRelative', { path }) },
  { re: /mcp_refs only allowed for AI nodes: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valMcpRefsAiOnly', { nodeId: id }) },
  { re: /Terminal node cannot have transitions: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valTerminalNoTransitions', { nodeId: id }) },
  { re: /(\w+_refs) not allowed for terminal node: (.+)/i, msg: (_, refs, id) => i18n.t('flowEditor.valRefsTerminalForbidden', { refs, nodeId: id }) },
  { re: /Executor node forbids on_failure: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valExecutorNoOnFailure', { nodeId: id }) },
  { re: /Handler config is required for (.+) on node: (.+)/i, msg: (_, handler, id) => i18n.t('flowEditor.valHandlerConfigRequired', { handler, nodeId: id }) },
  { re: /Handler transition is required for (.+) on node: (.+)/i, msg: (_, handler, id) => i18n.t('flowEditor.valHandlerTransitionRequired', { handler, nodeId: id }) },
  { re: /max_loop_count is required for cyclic transition (.+) on node: (.+)/i, msg: (_, handler, id) => i18n.t('flowEditor.valMaxLoopCountRequired', { label: handler, nodeId: id }) },
  { re: /(max_loop_count|keep_changes|session_policy) is allowed only for cyclic transition (.+) on node: (.+)/i, msg: (_, option, handler, id) => i18n.t('flowEditor.valCyclicOnlyAllowed', { option, handler, nodeId: id }) },
  { re: /session_policy must be new_session or resume_previous_session for handler on_rework on node: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valSessionPolicyInvalid', { nodeId: id }) },
  { re: /session_policy must be new_session or resume_previous_session for handler (.+) on node: (.+)/i, msg: (_, name, id) => i18n.t('flowEditor.valHandlerSessionPolicy', { nodeId: id, name }) },
  { re: /AI node requires routing_type: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valAiRequiresRoutingType', { nodeId: id }) },
  { re: /AI node routing_type must be static\|dynamic: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valAiRoutingTypeInvalid', { nodeId: id }) },
  { re: /AI static node requires on_success: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valAiStaticRequiresOnSuccess', { nodeId: id }) },
  { re: /AI static node must contain exactly one handler on_success: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valAiStaticSingleHandler', { nodeId: id }) },
  { re: /AI dynamic node requires at least one route handler \(on_success, on_rework or custom on_\*\): (.+)/i, msg: (_, id) => i18n.t('flowEditor.valAiDynamicRequiresHandler', { nodeId: id }) },
  { re: /on_rework is allowed only for ai, command and human gate nodes: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valOnReworkKindNotAllowed', { nodeId: id }) },
  { re: /keep_changes is required for on_rework handler on node: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valKeepChangesRequired', { nodeId: id }) },
  { re: /session_policy is required for on_rework handler on node: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valSessionPolicyRequired', { nodeId: id }) },
  { re: /human_input gate requires instruction: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valHumanInputRequiresInstruction', { nodeId: id }) },
  { re: /human_input gate requires execution_context artifact_ref entries: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valHumanInputRequiresContext', { nodeId: id }) },
  { re: /human_input without predecessor nodes cannot be submitted at runtime: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valHumanInputNoPredecessor', { nodeId: id }) },
  { re: /execution_context is required for human_input: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valExecutionContextNotSet', { nodeId: id }) },
  { re: /human_input supports only artifact_ref execution_context: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valHumanInputOnlyArtifactRef', { nodeId: id }) },
  { re: /human_input execution_context supports only transfer_mode=by_ref: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valHumanInputOnlyByRef', { nodeId: id }) },
  { re: /human_input execution_context supports only scope=run: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valHumanInputOnlyRunScope', { nodeId: id }) },
  { re: /human_input run-scoped artifact_ref requires node_id: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valHumanInputRequiresNodeId', { nodeId: id }) },
  { re: /human_input execution_context source node not found: (.+) -> (.+)/i, msg: (_, id, source) => i18n.t('flowEditor.valContextSourceNotFound', { nodeId: id, source }) },
  { re: /human_input execution_context source node must be ai\/command: (.+) -> (.+)/i, msg: (_, id, source) => i18n.t('flowEditor.valContextSourceKind', { nodeId: id, source }) },
  { re: /human_input execution_context must reference produced_artifacts: (.+) -> (.+):(.+)/i, msg: (_, id, source, path) => i18n.t('flowEditor.valContextMustReferenceProduced', { nodeId: id, source, path }) },
  { re: /(\w+) glob in file name is forbidden: (.+) -> (.+)/i, msg: (_, list, id, path) => i18n.t('flowEditor.valGlobForbidden', { list, nodeId: id, path }) },
  { re: /execution_context scope is required: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valContextScopeNotSet', { nodeId: id }) },
  { re: /(\w+) scope is required: (.+)/i, msg: (_, label, id) => i18n.t('flowEditor.valListScopeNotSet', { label, nodeId: id }) },
  { re: /Unsupported (\w+) scope: (.+)/i, msg: (_, label, id) => i18n.t('flowEditor.valScopeUnsupported', { label, nodeId: id }) },
  { re: /Unsupported execution_context transfer_mode: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valTransferModeUnsupported', { nodeId: id }) },
  { re: /execution_context transfer_mode=by_value is supported only for ai nodes: (.+)/i, msg: (_, id) => i18n.t('flowEditor.valTransferModeByValueAiOnly', { nodeId: id }) },
];

export function toRussianError(raw: unknown, fallback: string = i18n.t(DEFAULT_FALLBACK_KEY)): string {
  const text = raw == null ? '' : String(raw).trim();
  if (!text) {
    return fallback;
  }
  for (const entry of RULES) {
    const match = text.match(entry.re);
    if (match) {
      return typeof entry.msg === 'function' ? entry.msg(...match) : i18n.t(entry.msg);
    }
  }
  // A known error can include a path with Cyrillic characters.
  return /[\u0400-\u04FF]/.test(text) ? text : fallback;
}

function messageOf(error: unknown): string {
  if (typeof error === 'string') return error.trim();
  if (error && typeof error === 'object' && 'message' in error) {
    return String((error as { message?: unknown }).message ?? '').trim();
  }
  return '';
}

/**
 * Коды отказа сервера, у которых есть своя фраза в интерфейсе: текст сервера к ним —
 * английский и технический, а отказ видит человек в русском или английском интерфейсе.
 */
const KNOWN_ERROR_CODES: Readonly<Record<string, string>> = {
  audit_journal_unavailable: 'errors.auditJournalUnavailable',
};

/** Фраза известного кода отказа; у кода без своей фразы — пусто. */
export function knownErrorText(code: string | undefined): string {
  const key = code ? KNOWN_ERROR_CODES[code] : undefined;
  return key ? i18n.t(key) : '';
}

/** Отказ словами для экрана: известный код — своей фразой, иначе — сообщение ошибки, иначе — запасной текст. */
export function errorText(error: unknown, fallback: string): string {
  return knownErrorText(apiErrorCode(error)) || messageOf(error) || fallback;
}

/** Код отказа из конверта { status:'error', error:{ code } }: у ApiRequestError — его поле, у текста «код: текст» — начало. */
export function apiErrorCode(error: unknown): string | undefined {
  if (!error || typeof error !== 'object') return undefined;
  const code = (error as { code?: unknown }).code;
  if (typeof code === 'string' && code !== '') return code;
  return /^([a-z][a-z0-9_]+): /.exec(messageOf(error))?.[1];
}

/** Текст ошибки сервера без кода в начале («код: текст» → «текст»): код рядом уже назван. */
export function serverErrorDetail(error: unknown, code: string): string {
  const message = messageOf(error);
  return message.startsWith(`${code}: `) ? message.slice(code.length + 2) : message;
}
