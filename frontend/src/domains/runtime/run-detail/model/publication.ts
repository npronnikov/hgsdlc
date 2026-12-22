import type { RunLike, RunPrStateLike, RunRepositoryLike } from './types';

export function publication(run: RunLike | null, repo: RunRepositoryLike, states: RunPrStateLike[]) {
  const local = run?.publish_mode === 'local';
  const branch = run?.publish_mode === 'direct_push' ? repo.target_branch : repo.work_branch || run?.work_branch;
  const empty = !local && repo.publish_status === 'succeeded' && !repo.pr_url && !repo.pr_number && repo.push_status === 'skipped' && repo.pr_status === 'skipped';
  const errorStep = repo.publish_status === 'failed' ? 'commit' : repo.push_status === 'failed' ? 'push'
    : repo.pr_status === 'failed' ? 'create_pr' : null;
  const pr = states.find(state => state.alias === repo.alias && (state.pr_number ?? null) === (repo.pr_number ?? null)
    && (state.pr_url ?? null) === (repo.pr_url ?? null));
  return { branch, empty, errorStep, pr, local, cleared: !!run?.cleared_at };
}
