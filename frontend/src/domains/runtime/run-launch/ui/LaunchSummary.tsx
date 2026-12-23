import { BranchesOutlined, SafetyCertificateOutlined, DeploymentUnitOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UseRunLaunchResult } from '../hooks';
import type { RunLaunchFormValues } from '../model';

interface LaunchInfo {
  vm: UseRunLaunchResult;
  values: RunLaunchFormValues;
  changed: boolean;
}

export function LaunchSummary({ vm, values, changed }: LaunchInfo) {
  const { t } = useTranslation();
  const repositories = (values.repository_aliases ?? []).map(alias => {
    const repo = vm.selectedProjectRepositories.find(item => item.alias === alias);
    return { alias, branch: values.repository_branch_overrides?.[alias]?.trim() || repo?.default_branch || 'main' };
  });
  const publish = vm.publishModeSelectOptions.find(option => option.value === values.publish_mode)?.label ?? values.publish_mode;
  const gates = values.gate_mode === 'require_po_gates_only' ? t('runLaunch.gateModeRequirePoOnly')
    : values.gate_mode === 'skip_all_gates' ? t('runLaunch.gateModeSkipAll') : t('runLaunch.gateModeRequireAll');
  return (
    <div className="launch-summary" aria-live="polite">
      <span><BranchesOutlined /> {[...new Set(repositories.map(repo => repo.branch))].join(', ')}</span>
      <span><DeploymentUnitOutlined /> {publish}</span>
      <span><SafetyCertificateOutlined /> {gates}</span>
      {changed && <strong>{t('runView.changed')}</strong>}
    </div>
  );
}
