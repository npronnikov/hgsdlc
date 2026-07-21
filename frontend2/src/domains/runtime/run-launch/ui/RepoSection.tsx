/**
 * RepoSection — секция выбора репозитория на странице RunLaunch.
 * Порт 1:1 из frontend/src/pages/RunLaunch.jsx:528-733 (блок project row, repository aliases,
 * branch overrides, repository summary, alias mapping).
 *
 * R9 DOM-контракт: классы `run-launch-project-overrides`, `run-launch-project-row`,
 * `run-launch-repository-option`, `run-launch-repository-block`, `run-launch-repository-branches`,
 * `run-launch-repository-branch-row`, `run-launch-alias-mapping-fields` сохранены дословно.
 */

import { Alert, Button, Form, Input, Select, Tag } from 'antd';
import type { UseRunLaunchResult } from '../hooks';

interface RepoSectionProps {
  vm: UseRunLaunchResult;
}

export function RepoSection({ vm }: RepoSectionProps): JSX.Element {
  const {
    selectedProjectId,
    selectedProjectMissingProvider,
    selectedProjectRepositories,
    branchOverridesOpen,
    setBranchOverridesOpen,
    useMultipleRepositorySelection,
    selectedProjectRepositoryOptions,
    selectedFlowRequiresMultirepoProject,
    selectedFlowHasTooManyAliases,
    selectedFlowIsMultirepository,
    showRepositoryAliasSummary,
    flowAliasByProjectAlias,
    repositoryBranchOverridesValue,
    launchConfig,
    handleRepositoryAliasesChange,
  } = vm;

  return (
    <div className="run-launch-project-overrides">
      <div className="run-launch-project-row">
        <Form.Item
          label="Project"
          name="project_id"
          className="run-launch-control-item run-launch-project-item"
          rules={[{ required: true, message: 'Select project' }]}
        >
          <Select
            options={vm.projectOptions}
            value={selectedProjectId || undefined}
            onChange={vm.handleProjectChange}
          />
        </Form.Item>
        {selectedProjectMissingProvider && (
          <Alert
            className="run-launch-repository-incompatible"
            type="warning"
            showIcon
            message="Select SCM provider for this project before launching a run."
          />
        )}
        {selectedProjectRepositories.length > 0 && (
          <Button
            type="text"
            className="run-launch-branch-overrides-trigger"
            aria-expanded={branchOverridesOpen}
            onClick={() => setBranchOverridesOpen((value) => !value)}
          >
            Branch overrides
          </Button>
        )}
      </div>
      {selectedProjectRepositories.length > 0 && branchOverridesOpen && (
        <div className="run-launch-branch-overrides-fields">
          {selectedProjectRepositories.map((repository) => (
            <Form.Item
              key={repository.alias}
              label={`Checkout branch override for repo '${repository.alias}'`}
              name={['repository_branch_overrides', repository.alias]}
              className="run-launch-repository-branch-override"
            >
              <Input placeholder={repository.default_branch || 'main'} />
            </Form.Item>
          ))}
        </div>
      )}
      {selectedProjectRepositoryOptions.length > 0 &&
        (useMultipleRepositorySelection ? (
          <Form.Item
            label="Repositories to be used for this launch"
            name="repository_aliases"
            className="run-launch-control-item"
            rules={[{ required: true, message: 'Select repositories' }]}
          >
            <Select
              mode="multiple"
              options={selectedProjectRepositoryOptions}
              optionLabelProp="tagLabel"
              placeholder="Select repository aliases"
              onChange={handleRepositoryAliasesChange}
            />
          </Form.Item>
        ) : (
          <Form.Item
            label="Repositories to be used for this launch"
            name="repository_aliases"
            className="run-launch-control-item"
            rules={[{ required: true, message: 'Select repository' }]}
            getValueProps={(value) => ({
              value: Array.isArray(value) ? value[0] : undefined,
            })}
            getValueFromEvent={(value) => (value ? [value] : [])}
          >
            <Select
              options={selectedProjectRepositoryOptions}
              optionLabelProp="tagLabel"
              placeholder="Select repository alias"
            />
          </Form.Item>
        ))}
      {showRepositoryAliasSummary && (
        <div className="run-launch-repository-block">
          {selectedFlowHasTooManyAliases ? (
            <div className="run-launch-repository-incompatible">
              This flow is not suitable for the selected repositories.
            </div>
          ) : selectedFlowRequiresMultirepoProject ? (
            <Alert
              className="run-launch-repository-incompatible"
              type="warning"
              showIcon
              message="Multirepository flows require a multirepository project."
            />
          ) : (
            <div className="run-launch-repository-branches" aria-label="Selected repository branches">
              {selectedProjectRepositories.map((repository) => {
                const override = String(
                  repositoryBranchOverridesValue?.[repository.alias] || '',
                ).trim();
                const defaultBranch = repository.default_branch || 'main';
                const effectiveBranch = override || defaultBranch;
                const flowAlias =
                  flowAliasByProjectAlias[repository.alias] ||
                  (launchConfig?.multirepository ? 'context only' : '—');
                return (
                  <div key={repository.alias} className="run-launch-repository-branch-row">
                    <div className="run-launch-repository-branch-cell">
                      <span className="run-launch-repository-label">repo alias</span>
                      <span className="mono run-launch-repository-value run-launch-repository-alias-value">
                        {repository.alias}
                      </span>
                    </div>
                    <div className="run-launch-repository-branch-cell">
                      <span className="run-launch-repository-label">flow alias</span>
                      <span className="mono run-launch-repository-value run-launch-repository-flow-alias-value">
                        {flowAlias}
                      </span>
                    </div>
                    <div className="run-launch-repository-branch-cell">
                      <span className="run-launch-repository-label">branch</span>
                      <span className="mono run-launch-repository-value run-launch-repository-branch-value">
                        {effectiveBranch}
                      </span>
                    </div>
                    {override && <Tag className="run-launch-repository-branch-tag">override</Tag>}
                  </div>
                );
              })}
            </div>
          )}
        </div>
      )}
      {selectedFlowIsMultirepository && vm.selectedProjectIsMultirepo && (
        <AliasMappingBlock vm={vm} />
      )}
    </div>
  );
}

function AliasMappingBlock({ vm }: RepoSectionProps): JSX.Element | null {
  const {
    repositoryMappingOpen,
    setRepositoryMappingOpen,
    selectedProjectAliasOptionsForMapping,
    flowAliasByProjectAlias,
    flowAliasOptionsForMapping,
    handleFlowAliasMappingChange,
    selectedFlowId,
  } = vm;
  // mirror v1 conditional: only show toggle when both selectedProjectIsMultirepo and a multirepo flow is selected.
  if (!selectedFlowId || !repositoryMappingOpen) {
    if (!selectedFlowId) return null;
  }
  return (
    <>
      <Button
        type="text"
        className="run-launch-branch-overrides-trigger"
        aria-expanded={repositoryMappingOpen}
        onClick={() => setRepositoryMappingOpen((value) => !value)}
      >
        Map aliases
      </Button>
      {repositoryMappingOpen && selectedProjectAliasOptionsForMapping.length > 0 && (
        <div className="run-launch-alias-mapping-fields">
          {selectedProjectAliasOptionsForMapping.map((projectAliasOption) => (
            <div key={projectAliasOption.value} className="run-launch-alias-mapping-row">
              <div className="run-launch-alias-mapping-cell">
                <span className="run-launch-repository-label">project alias</span>
                <Select
                  value={projectAliasOption.value}
                  options={selectedProjectAliasOptionsForMapping}
                  disabled
                />
              </div>
              <div className="run-launch-alias-mapping-cell">
                <span className="run-launch-repository-label">flow alias</span>
                <Select
                  allowClear
                  value={flowAliasByProjectAlias[projectAliasOption.value] || undefined}
                  options={flowAliasOptionsForMapping}
                  placeholder="—"
                  onChange={(value) =>
                    handleFlowAliasMappingChange(projectAliasOption.value, value)
                  }
                />
              </div>
            </div>
          ))}
        </div>
      )}
    </>
  );
}
