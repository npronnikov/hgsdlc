import { useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { ApiRequestError, withIdempotencyKey } from '@shared/index';
import { fetchProjects, startProfileRun } from '../api';
import type { ProjectLaunchProfile } from '../model';

export function useProfileLaunch() {
  const navigate = useNavigate();
  const [projects, setProjects] = useState<Awaited<ReturnType<typeof fetchProjects>>>();
  const [error, setError] = useState<string>();
  const [loading, setLoading] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const submission = useRef<{ key: string; headers: Record<string, string> }>();
  const busy = useRef(false);

  useEffect(() => {
    let active = true;
    setError(undefined);
    void fetchProjects().then(items => {
      if (active) setProjects(items);
    }).catch((err: Error) => {
      if (active) setError(err.message);
    });
    return () => { active = false; };
  }, [attempt]);

  async function launch(profile: ProjectLaunchProfile, task: string) {
    if (busy.current) return true;
    busy.current = true;
    setLoading(true);
    setError(undefined);
    const key = JSON.stringify([profile.project_id, profile.id, profile.resource_version, task]);
    if (submission.current?.key !== key) submission.current = { key, headers: withIdempotencyKey() };
    try {
      const result = await startProfileRun(profile, task, submission.current.headers);
      if (!result?.run_id) throw new Error('Missing run_id');
      navigate('/run-console?runId=' + encodeURIComponent(result.run_id));
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
      if (err instanceof ApiRequestError && [403, 404, 409].includes(err.status)) return false;
    } finally {
      busy.current = false;
      setLoading(false);
    }
    return true;
  }

  return { projects, loading, error, launch, retry: () => setAttempt(value => value + 1) };
}
