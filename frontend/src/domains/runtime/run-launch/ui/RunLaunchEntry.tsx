import { ArrowUpOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Form, Select } from 'antd';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useSearchParams } from 'react-router-dom';
import { canUseRunConsole, useAuth } from '@shared/index';
import { useLaunchProfileSearch } from '../hooks';
import { useProfileLaunch } from '../hooks/useProfileLaunch';
import type { ProjectLaunchProfile } from '../model';
import { LaunchProfileSelect } from './LaunchProfileSelect';
import { FeatureRequestComposer } from './ParamsSection';
import { RunLaunchPage } from './RunLaunchPage';

export function RunLaunchEntry() {
  const { user } = useAuth();
  return canUseRunConsole(user) ? <RunLaunchPage /> : <ProfileLaunch />;
}

export function ProfileLaunch() {
  const { t } = useTranslation();
  const [params] = useSearchParams();
  const { projects, loading, error, launch, retry } = useProfileLaunch();
  const [projectId, setProjectId] = useState(params.get('projectId'));
  const [profile, setProfile] = useState<ProjectLaunchProfile>();
  const [form] = Form.useForm<{ feature_request: string }>();
  const task = Form.useWatch('feature_request', form);
  const project = projects?.find(item => item.id === projectId);
  const search = useLaunchProfileSearch(project?.id ?? null);
  const repository = project?.repositories?.find(item => item.alias === profile?.product_owner_repository_alias);
  const ready = !!project && !!profile && !!task?.trim() && !loading;

  const submit = async () => {
    if (!ready) return;
    const keepProfile = await launch(profile, task);
    if (!keepProfile) setProfile(undefined);
  };

  return <div className="run-launch-page launch-compact">
    <Card className="run-launch-form-card">
      <Form form={form} layout="vertical" disabled={loading} onFinish={submit} onKeyDown={event => {
        if (event.key === 'Enter' && (event.ctrlKey || event.metaKey) && !event.nativeEvent.isComposing) {
          event.preventDefault();
          if (ready && !event.repeat) form.submit();
        }
      }}>
        <div className="run-launch-section run-launch-section-task">
          <h1><label htmlFor="run-launch-feature-request">{t('runView.heading')}</label></h1>
          <FeatureRequestComposer compact />
        </div>
        <div className="run-launch-section launch-picks">
          <Select className="run-launch-project-overrides" aria-label={t('runLaunch.fieldProject')}
            data-testid="launch-project" placeholder={t('runLaunch.fieldProject')} value={project?.id}
            showSearch optionFilterProp="label" loading={!projects && !error}
            options={projects?.map(item => ({ value: item.id, label: item.name || item.id }))}
            onChange={id => { setProjectId(id); setProfile(undefined); }} />
          <LaunchProfileSelect key={projectId} compact manual={false} projectId={project?.id ?? null}
            search={{ ...search, results: search.results.filter(item => item.shared_with_product_owner) }}
            selectedProfile={profile && { value: profile.id, label: profile.name }}
            onSelect={setProfile} onClear={() => setProfile(undefined)} />
          <Button type="text" className="launch-send" data-testid="launch-run" htmlType="submit"
            aria-label={t('runLaunch.launchButton')}
            icon={<ArrowUpOutlined />} disabled={!ready} loading={loading} />
        </div>
        {profile && <div className="launch-summary" aria-live="polite">
          <span>{profile.flow_canonical_name}</span>
          <span>{profile.product_owner_repository_alias} · {repository?.default_branch || 'main'}</span>
          <span>{t('projectSettings.launchProfilesPublishModes.' + profile.publish_mode, { defaultValue: profile.publish_mode })}</span>
          <span>{t(profile.gate_mode === 'require_po_gates_only' ? 'runLaunch.gateModeRequirePoOnly'
            : profile.gate_mode === 'skip_all_gates' ? 'runLaunch.gateModeSkipAll' : 'runLaunch.gateModeRequireAll')}</span>
        </div>}
        {error && <Alert type="error" message={error} action={!projects && <Button onClick={retry}>{t('common.retry')}</Button>} />}
      </Form>
    </Card>
  </div>;
}
