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
  {
    re: /Frontmatter field '(.+)' is required for coding_agent (.+)/i,
    msg: (_, field, agent) => i18n.t('errors.frontmatterFieldRequired', { field, agent }),
  },
  { re: /Frontmatter field '(.+)' must not be blank/i, msg: (_, field) => i18n.t('errors.frontmatterFieldNotBlank', { field }) },
  { re: /Frontmatter field '(.+)' must not be empty/i, msg: (_, field) => i18n.t('errors.frontmatterFieldNotEmpty', { field }) },
  { re: /files are required/i, msg: 'errors.skillFilesRequired' },
  { re: /package must contain exactly one SKILL\.md/i, msg: 'errors.skillPackageSingleSkillMd' },
  { re: /duplicate file path: (.+)/i, msg: (_, path) => i18n.t('errors.duplicateFilePath', { path }) },
  { re: /name is required/i, msg: 'errors.nameRequired' },
  { re: /description is required/i, msg: 'errors.descriptionRequired' },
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
  { re: /Invalid flow_yaml: (.+)/i, msg: (_, detail) => i18n.t('errors.invalidFlowYaml', { detail }) },
  { re: /Unable to parse flow_yaml: (.+)/i, msg: (_, detail) => i18n.t('errors.flowYamlParseFailed', { detail }) },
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
];

export function toRussianError(raw: unknown, fallback: string = i18n.t(DEFAULT_FALLBACK_KEY)): string {
  const text = raw == null ? '' : String(raw).trim();
  if (!text) {
    return fallback;
  }
  if (/[\u0400-\u04FF]/.test(text)) {
    return text;
  }
  for (const entry of RULES) {
    const match = text.match(entry.re);
    if (match) {
      return typeof entry.msg === 'function' ? entry.msg(...match) : i18n.t(entry.msg);
    }
  }
  return fallback;
}
