import { Navigate, useNavigate, useSearchParams } from 'react-router-dom';
import RunListView from '../components/run/RunListView.jsx';
import RunDetailView from '../components/run/RunDetailView.jsx';
import { useAuth } from '../auth/AuthContext.jsx';
import { getRunDetailPath, isProductOwner } from '../auth/roleModel.js';

// Тонкий роутер страницы: без runId — список прогонов, с runId — детальный вид.
// Сами вью вынесены в components/run/ (H2): RunConsole был God-компонентом ~2000 строк.
export default function RunConsole() {
  const navigate = useNavigate();
  const { user } = useAuth();
  const [searchParams] = useSearchParams();
  const runId = searchParams.get('runId');
  const statusFilter = searchParams.get('status');
  const projectFilter = searchParams.get('projectId');
  const searchText = searchParams.get('search');

  if (runId && isProductOwner(user)) {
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

  return <RunDetailView runId={runId} />;
}
