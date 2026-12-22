import { Navigate, useNavigate, useSearchParams } from 'react-router-dom';
import { useAuth, getRunDetailPath, canUseProductLaunch, canUseRunConsole } from '@shared/index';
import { RunListView } from './RunListView';
import { RunDetailView } from './RunDetailView';

/**
 * RunConsolePage — порт frontend/src/pages/RunConsole.jsx (35 строк).
 *
 * Тонкий роутер страницы: без runId — список прогонов, с runId — детальный вид.
 * При доступном product surface без console capability runId открывается через /product-pipeline.
 * Сами вью вынесены в RunListView/RunDetailView (H2): RunConsole в v1 был God-компонентом ~2000 строк.
 */
export function RunConsolePage(): JSX.Element {
  const navigate = useNavigate();
  const { user } = useAuth();
  const [searchParams, setSearchParams] = useSearchParams();
  const runId = searchParams.get('runId');
  const statusFilter = searchParams.get('status');
  const projectFilter = searchParams.get('projectId');
  const searchText = searchParams.get('search');

  if (runId && canUseProductLaunch(user) && !canUseRunConsole(user)) {
    return <Navigate to={getRunDetailPath(user, runId)} replace />;
  }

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

  return <RunDetailView key={runId} runId={runId} canOperate={canUseRunConsole(user)} simple={searchParams.get('view') === 'simple'}
    onViewChange={simple => {
      const next = new URLSearchParams(searchParams);
      if (simple) next.set('view', 'simple');
      else next.delete('view');
      setSearchParams(next);
    }} />;
}

export default RunConsolePage;
