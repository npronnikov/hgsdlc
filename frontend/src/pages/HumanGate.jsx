import { useNavigate, useSearchParams } from 'react-router-dom';
import HumanGatePanel from '../components/run/HumanGatePanel.jsx';

export default function HumanGate() {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const runId = searchParams.get('runId');
  const gateId = searchParams.get('gateId');

  return (
    <HumanGatePanel
      runId={runId}
      gateId={gateId}
      onResolved={() => navigate(`/run-console?runId=${runId}`)}
    />
  );
}
