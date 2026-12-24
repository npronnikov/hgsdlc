import { useTranslation } from 'react-i18next';
import type { UseExternalGatePreflightResult, UseRunLaunchResult } from '../hooks';
import type { RunLaunchFormValues } from '../model';

export function useLaunchIssue(vm: UseRunLaunchResult, values: RunLaunchFormValues,
  gates: UseExternalGatePreflightResult, gatesReady: boolean, applying: boolean) {
  const { t } = useTranslation();
  const issue = (message: string, field: string, retry?: () => void) => ({ message, field, retry });
  const pending = () => issue(t('runView.gateLoading'), '');
  if (!vm.selectedProjectId && vm.requestedProjectUnavailable) return issue(t('runView.projectUnavailable'), 'project_id');
  if (!vm.selectedProjectId) return issue(t('runLaunch.validationSelectProject'), 'project_id');
  if (vm.selectedProjectMissingProvider) return issue(t('runLaunch.missingProviderWarning'), 'project_id');
  if (applying || vm.launchConfig.loading) return pending();
  if (vm.publishModes.error) return issue(t('runView.publishError'), 'publish_mode', vm.publishModes.retry);
  if (vm.publishModes.loading) return issue(t('runView.publishLoading'), 'publish_mode');
  if (!vm.selectedFlowId) return issue(t('runView.select'), 'flow_id');
  if (vm.launchConfig.error) return issue(t('runLaunch.errorLoadConfig'), 'flow_id');
  if (vm.selectedFlowRequiresMultirepoProject || vm.selectedFlowHasTooManyAliases) {
    return issue(t('runLaunch.flowNotSuitable'), 'flow_id');
  }
  if (vm.selectedRepositoryAliasesValue?.length === 0) return issue(t('runLaunch.validationSelectRepositories'), 'repository_aliases');
  if (vm.repositoryMappingState && !vm.repositoryMappingState.launchable) {
    return issue(t('runLaunch.errorMapAliases'), 'mapping');
  }
  if (vm.showProjectArtifactsRepositorySelect && !values.repository_aliases?.includes(values.flow_repository_alias || '')) {
    return issue(t('runLaunch.validationSelectArtifactsRepo'), 'flow_repository_alias');
  }
  if (vm.modelPreflight?.loading || vm.mcpPreflight.loading || gates.loading) return pending();
  if (!vm.mcpPreflight.ready) return issue(t('runLaunch.mcpUnavailable'), 'flow_id');
  if (vm.modelPreflight && !vm.modelPreflight.ready) {
    return issue(t('runLaunch.modelsUnavailable'), 'flow_id', vm.modelPreflight.retry);
  }
  if (gates.error) return issue(t('runView.gateError'), 'flow_id', gates.retry);
  if (!gatesReady) {
    if (!gates.resolvedFor) return pending();
    if (gates.nodes.some(node => node.status === 'missing')) return issue(t('runView.checkGate'), 'flow_id');
    const unresolved = gates.nodes.find(node => node.status === 'choice_required'
      && !node.active_adapters.some(adapter => adapter.id === values.external_gate_bindings?.[node.node_id]));
    return issue(t('runView.chooseGate'), unresolved ? 'external_gate_bindings_' + unresolved.node_id : 'flow_id');
  }
  const missing = vm.requiredEnvVars?.find(key => !values.env?.[key]?.trim());
  if (missing) return issue(t('runLaunch.validationEnterEnvValue', { key: missing }), 'env_' + missing);
  if (!vm.publishModeSelectOptions.some(option => !option.disabled && option.value === vm.publishModeValue)) {
    return issue(t('runLaunch.validationSelectPublishMode'), 'publish_mode');
  }
  return null;
}
