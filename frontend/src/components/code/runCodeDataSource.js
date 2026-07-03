import { apiRequest } from '../../api/request.js';

// Data source adapter binding the shared CodeChangesWorkbench to the run-level
// code editor endpoints. A parallel gate adapter could expose the same shape.
export function createRunCodeDataSource(runId) {
  const enc = encodeURIComponent;
  return {
    fullTree: true,
    loadChanges() {
      return apiRequest(`/runs/${runId}/changes`);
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
    saveFile(path, { content, baseHash }) {
      return apiRequest(`/runs/${runId}/file?path=${enc(path)}`, {
        method: 'PUT',
        body: JSON.stringify({ content, base_hash: baseHash }),
      });
    },
  };
}
