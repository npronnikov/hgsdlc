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
import { useTranslation } from 'react-i18next';
import type { UseRunLaunchResult } from '../hooks';

interface RepoSectionProps {
  vm: UseRunLaunchResult;
}

export function RepoSection({ vm }: RepoSectionProps): JSX.Element {
  const { t } = useTranslation();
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
          label={t('runLaunch.fieldProject')}
          name="project_id"
          className="run-launch-control-item run-launch-project-item"
          rules={[{ required: true, message: t('runLaunch.validationSelectProject') }]}
        >
          <Select
            showSearch
            optionFilterProp="label"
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
            message={t('runLaunch.missingProviderWarning')}
          />
        )}
        {selectedProjectRepositories.length > 0 && (
          <Button
            type="text"
            className="run-launch-branch-overrides-trigger"
            aria-expanded={branchOverridesOpen}
            onClick={() => setBranchOverridesOpen((value) => !value)}
          >
            {t('runLaunch.branchOverrides')}
          </Button>
        )}
      </div>
      {selectedProjectRepositories.length > 0 && (
        <div className="run-launch-branch-overrides-fields" hidden={!branchOverridesOpen}>
          {selectedProjectRepositories.map((repository) => (
            <Form.Item
              key={repository.alias}
              label={t('runLaunch.checkoutBranchOverride', { alias: repository.alias })}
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
            label={t('runLaunch.repositoriesToUse')}
            name="repository_aliases"
            className="run-launch-control-item"
            rules={[{ required: true, message: t('runLaunch.validationSelectRepositories') }]}
          >
            <Select
              mode="multiple"
              options={selectedProjectRepositoryOptions}
              optionLabelProp="tagLabel"
              placeholder={t('runLaunch.placeholderSelectRepositoryAliases')}
              onChange={handleRepositoryAliasesChange}
            />
          </Form.Item>
        ) : (
          <Form.Item
            label={t('runLaunch.repositoriesToUse')}
            name="repository_aliases"
            className="run-launch-control-item"
            rules={[{ required: true, message: t('runLaunch.validationSelectRepository') }]}
            getValueProps={(value) => ({
              value: Array.isArray(value) ? value[0] : undefined,
            })}
            getValueFromEvent={(value) => (value ? [value] : [])}
          >
            <Select
              options={selectedProjectRepositoryOptions}
              optionLabelProp="tagLabel"
              placeholder={t('runLaunch.placeholderSelectRepositoryAlias')}
            />
          </Form.Item>
        ))}
      {showRepositoryAliasSummary && (
        <div className="run-launch-repository-block">
          {selectedFlowHasTooManyAliases ? (
            <div className="run-launch-repository-incompatible">
              {t('runLaunch.flowNotSuitable')}
            </div>
          ) : selectedFlowRequiresMultirepoProject ? (
            <Alert
              className="run-launch-repository-incompatible"
              type="warning"
              showIcon
              message={t('runLaunch.multirepoRequiresMultirepo')}
            />
          ) : (
            <div className="run-launch-repository-branches" aria-label={t('runLaunch.ariaSelectedBranches')}>
              {selectedProjectRepositories.map((repository) => {
                const override = String(
                  repositoryBranchOverridesValue?.[repository.alias] || '',
                ).trim();
                const defaultBranch = repository.default_branch || 'main';
                const effectiveBranch = override || defaultBranch;
                const flowAlias =
                  flowAliasByProjectAlias[repository.alias] ||
                  (launchConfig?.multirepository ? t('runLaunch.contextOnly') : '—');
                return (
                  <div key={repository.alias} className="run-launch-repository-branch-row">
                    <div className="run-launch-repository-branch-cell">
                      <span className="run-launch-repository-label">{t('runLaunch.repoAliasLabel')}</span>
                      <span className="mono run-launch-repository-value run-launch-repository-alias-value">
                        {repository.alias}
                      </span>
                    </div>
                    <div className="run-launch-repository-branch-cell">
                      <span className="run-launch-repository-label">{t('schedule.flowAlias')}</span>
                      <span className="mono run-launch-repository-value run-launch-repository-flow-alias-value">
                        {flowAlias}
                      </span>
                    </div>
                    <div className="run-launch-repository-branch-cell">
                      <span className="run-launch-repository-label">{t('runLaunch.branchLabel')}</span>
                      <span className="mono run-launch-repository-value run-launch-repository-branch-value">
                        {effectiveBranch}
                      </span>
                    </div>
                    {override && <Tag className="run-launch-repository-branch-tag">{t('runLaunch.overrideTag')}</Tag>}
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
  const { t } = useTranslation();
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
        {t('runLaunch.mapAliases')}
      </Button>
      {repositoryMappingOpen && selectedProjectAliasOptionsForMapping.length > 0 && (
        <div className="run-launch-alias-mapping-fields">
          {selectedProjectAliasOptionsForMapping.map((projectAliasOption) => (
            <div key={projectAliasOption.value} className="run-launch-alias-mapping-row">
              <div className="run-launch-alias-mapping-cell">
                <span className="run-launch-repository-label">{t('schedule.projectAlias')}</span>
                <Select
                  value={projectAliasOption.value}
                  options={selectedProjectAliasOptionsForMapping}
                  disabled
                />
              </div>
              <div className="run-launch-alias-mapping-cell">
                <span className="run-launch-repository-label">{t('schedule.flowAlias')}</span>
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
