import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { fetchCodingAgentCatalog, type CodingAgentCatalog } from '../api/codingAgents';
import { message } from '../ui/notifications';

const EMPTY_CATALOG: CodingAgentCatalog = {
  default_coding_agent: '', agents: [], reserved_repository_aliases: [],
};

export function useCodingAgents() {
  const { t } = useTranslation();
  const [catalog, setCatalog] = useState(EMPTY_CATALOG);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);

  useEffect(() => {
    const controller = new AbortController();
    void fetchCodingAgentCatalog(controller.signal).then((data) => {
      if (!Array.isArray(data?.agents) || !Array.isArray(data?.reserved_repository_aliases)) {
        throw new Error('Invalid coding agent catalog');
      }
      if (!controller.signal.aborted) setCatalog(data);
    }).catch((err) => {
      if (!controller.signal.aborted) {
        setError(err);
        message.errorFrom(err, t('settingsPage.failedLoadAgentCommands'));
      }
    }).finally(() => {
      if (!controller.signal.aborted) setLoading(false);
    });
    return () => controller.abort();
  }, [t]);

  const options = useMemo(() => catalog.agents.map((agent) => ({ value: agent.id, label: agent.label })), [catalog.agents]);
  return { ...catalog, options, loading, error };
}
