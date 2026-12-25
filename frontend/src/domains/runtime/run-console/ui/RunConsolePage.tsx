import { useContext } from 'react';
import { RunViewContext } from '@shared/lib/runView';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useAuth, canUseRunConsole } from '@shared/index';
import { RunListView } from './RunListView';
import { RunDetailView } from './RunDetailView';

export function RunConsolePage(): JSX.Element {
  const navigate = useNavigate();
  const { user } = useAuth();
  const mode = useContext(RunViewContext);
  const [searchParams] = useSearchParams();
  const runId = searchParams.get('runId');
  const statusFilter = searchParams.get('status');
  const projectFilter = searchParams.get('projectId');
  const searchText = searchParams.get('search');

  if (!runId) {
    return (
      <RunListView
        key={`${statusFilter || ''}:${projectFilter || ''}:${searchText || ''}`}
        navigate={navigate}
        initialStatusFilter={statusFilter}
        initialProjectFilter={projectFilter}
        initialSearchText={searchText}
      />
    );
  }

  return <RunDetailView key={JSON.stringify([user?.id ?? user?.username, runId])} runId={runId} canOperate={canUseRunConsole(user)}
    simple={!canUseRunConsole(user) || mode === 'simple'} />;
}

export default RunConsolePage;
