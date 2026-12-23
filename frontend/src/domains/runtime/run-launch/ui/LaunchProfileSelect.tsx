import { Alert, Select, Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import type { LaunchProfileSearch } from '../hooks';
import type { ProjectLaunchProfile } from '../model';

interface Props {
  search: LaunchProfileSearch;
  compact: boolean;
  projectId: string | null;
  manual: boolean;
  selectedProfile?: { value: string; label: string };
  onSelect: (profile: ProjectLaunchProfile) => void;
  onClear: () => void;
}

export function LaunchProfileSelect({ compact, search, projectId, manual, selectedProfile, onSelect, onClear }: Props) {
  const { t } = useTranslation();
  return (
    <Select
      disabled={compact && !projectId}
      className="run-launch-profile-search"
      aria-label={t('runLaunch.launchProfileSearchPlaceholder')}
      placeholder={compact ? t(manual ? 'runView.manual' : 'runView.choose') : t('runLaunch.launchProfileSearchPlaceholder')}
      showSearch
      filterOption={false}
      allowClear
      labelInValue
      value={selectedProfile ?? null}
      searchValue={search.searchText}
      open={search.open}
      loading={search.searching}
      onOpenChange={search.setOpen}
      notFoundContent={search.status === 'error' ? (
        <Alert type="error" showIcon message={t('runLaunch.launchProfileSearchError')} />
      ) : search.searching ? (
        <span className="run-launch-profile-search-status" role="status">
          <Spin size="small" />
          <span>{t('common.loading')}</span>
        </span>
      ) : search.status === 'success' ? t('runLaunch.launchProfileNoneFound') : null}
      options={search.results.map((item) => ({
        value: item.id,
        profile: item,
        label: (
          <div className="run-launch-profile-search-option">
            <span className="run-launch-profile-search-name">{item.name}</span>
            <span className="run-launch-profile-search-flow">({item.flow_canonical_name})</span>
            {item.project_name && (
              <span className="run-launch-profile-search-project">{item.project_name}</span>
            )}
          </div>
        ),
      }))}
      onSearch={(value: string) => search.setSearchText(value)}
      onSelect={(_value, option: { profile?: ProjectLaunchProfile }) => {
        if (option.profile) {
          onSelect(option.profile);
        }
      }}
      onClear={onClear}
    />
  );
}
