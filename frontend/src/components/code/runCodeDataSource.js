import { apiRequest } from '../../api/request.js';

function normalizeChange(change, repoAlias = '') {
  return {
    ...change,
    repo_alias: change?.repo_alias || repoAlias || '',
  };
}

function normalizeRepositoryGroups(data) {
  return (Array.isArray(data?.repositories) ? data.repositories : [])
    .map((repository) => ({
      alias: repository?.alias || '',
      changes: (Array.isArray(repository?.changes) ? repository.changes : [])
        .map((change) => normalizeChange(change, repository?.alias || '')),
      files_changed: repository?.files_changed || 0,
      added_lines: repository?.added_lines || 0,
      removed_lines: repository?.removed_lines || 0,
    }))
    .filter((repository) => repository.alias && repository.changes.length > 0);
}

function normalizeChangesResponse(data) {
  const repositories = normalizeRepositoryGroups(data);
  const changes = Array.isArray(data?.changes)
    ? data.changes.map((change) => normalizeChange(change))
    : repositories.flatMap((repository) => repository.changes);
  return {
    ...data,
    changes,
    repositories,
  };
}

// Data source adapter binding the shared CodeChangesWorkbench to the run-level
// code editor endpoints. A parallel gate adapter could expose the same shape.
export function createRunCodeDataSource(runId) {
  const enc = encodeURIComponent;
  return {
    fullTree: true,
    loadChanges() {
      return apiRequest(`/runs/${runId}/changes`).then(normalizeChangesResponse);
    },
    loadTree(path) {
      const query = path ? `?path=${enc(path)}` : '';
      return apiRequest(`/runs/${runId}/tree${query}`);
    },
    loadDiff(path) {
      return apiRequest(`/runs/${runId}/diff?path=${enc(path)}`);
    },
    loadFile(path) {
      return apiRequest(`/runs/${runId}/file?path=${enc(path)}`);
    },
    loadRaw(path) {
      const token = localStorage.getItem('authToken');
      const headers = {};
      if (token) headers.Authorization = `Bearer ${token}`;
      return fetch(`/api/runs/${runId}/file/raw?path=${enc(path)}`, { headers })
        .then(async (response) => {
          if (!response.ok) {
            const message = await response.text();
            throw new Error(message || response.statusText);
          }
          return response.blob();
        });
    },
    saveFile(path, { content, baseHash }) {
      return apiRequest(`/runs/${runId}/file?path=${enc(path)}`, {
        method: 'PUT',
        body: JSON.stringify({ content, base_hash: baseHash }),
      });
    },
  };
}
