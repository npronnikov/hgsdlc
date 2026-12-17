/**
 * requestsApi — все apiRequest для страницы publication requests.
 * Порт дословный из frontend/src/pages/Requests.jsx (load, approve, reject, retry).
 *
 * Граница api: snake_case ответа → camelCase модели (PublicationRequest / PublicationJob).
 */

import type { TFunction } from 'i18next';
import { apiRequest } from '@shared/index';
import { i18n } from '@shared/i18n';

/** Статусы publications. */
export type PublicationStatus =
  | 'pending_approval'
  | 'approved'
  | 'publishing'
  | 'published'
  | 'failed'
  | 'rejected'
  | (string & {});

/** Сырой запрос публикации (snake_case). */
export interface PublicationRequestApi {
  id: string;
  entity_type: string;
  entity_id: string;
  version: string;
  canonical_name?: string;
  author?: string;
  status?: string;
  approval_count?: number;
  required_approvals?: number;
  created_at?: string;
  updated_at?: string;
  last_error?: string | null;
}

/** Сырой job публикации. */
export interface PublicationJobApi {
  id?: string;
  request_id: string;
  status?: string;
  step?: string;
  attempt_no?: number;
  branch_name?: string | null;
  pr_url?: string | null;
  pr_number?: number | null;
  commit_sha?: string | null;
  error?: string | null;
  started_at?: string | null;
  finished_at?: string | null;
}

/** Модель request после merge с его последним job'ом. */
export interface PublicationRequestRow {
  id: string;
  entityType: string;
  entityId: string;
  version: string;
  canonicalName: string;
  author: string;
  status: string;
  approvalCount: number;
  requiredApprovals: number;
  createdAt: string;
  updatedAt: string;
  lastError: string | null;
  // Из job:
  jobId: string | null;
  jobStatus: string | null;
  jobStep: string | null;
  attemptNo: number | null;
  branchName: string | null;
  prUrl: string | null;
  prNumber: number | null;
  commitSha: string | null;
  jobError: string | null;
  jobStartedAt: string | null;
  jobFinishedAt: string | null;
}

export interface ListRequestsResult {
  requests: PublicationRequestRow[];
  jobs: PublicationJobApi[];
}

function str(v: unknown, def = ''): string {
  return v == null ? def : String(v);
}

function numOrNull(v: unknown): number | null {
  if (v == null) return null;
  const n = Number(v);
  return Number.isFinite(n) ? n : null;
}

function mapRequestWithJob(req: PublicationRequestApi, job?: PublicationJobApi): PublicationRequestRow {
  return {
    id: str(req.id),
    entityType: str(req.entity_type),
    entityId: str(req.entity_id),
    version: str(req.version),
    canonicalName: str(req.canonical_name),
    author: str(req.author),
    status: str(req.status),
    approvalCount: Number(req.approval_count ?? 0),
    requiredApprovals: Number(req.required_approvals ?? 0),
    createdAt: str(req.created_at),
    updatedAt: str(req.updated_at),
    lastError: req.last_error ?? null,
    jobId: job?.id ?? null,
    jobStatus: job?.status ?? null,
    jobStep: job?.step ?? null,
    attemptNo: numOrNull(job?.attempt_no),
    branchName: job?.branch_name ?? null,
    prUrl: job?.pr_url ?? null,
    prNumber: numOrNull(job?.pr_number),
    commitSha: job?.commit_sha ?? null,
    jobError: job?.error ?? null,
    jobStartedAt: job?.started_at ?? null,
    jobFinishedAt: job?.finished_at ?? null,
  };
}

/** Загрузить requests + jobs, смержить по request_id (latest first wins). Порт load() из Requests.jsx. */
export async function listRequests(statusFilter: string | null): Promise<ListRequestsResult> {
  const query = statusFilter ? `?status=${encodeURIComponent(statusFilter)}` : '';
  const [reqData, jobsData] = await Promise.all([
    apiRequest<PublicationRequestApi[]>(`/publications/requests${query}`),
    apiRequest<PublicationJobApi[]>('/publications/jobs'),
  ]);
  const requests = Array.isArray(reqData) ? reqData : [];
  const jobs = Array.isArray(jobsData) ? jobsData : [];
  const latestJobByRequestId = new Map<string, PublicationJobApi>();
  for (const job of jobs) {
    if (!latestJobByRequestId.has(job.request_id)) {
      latestJobByRequestId.set(job.request_id, job);
    }
  }
  const rows = requests.map((req) => mapRequestWithJob(req, latestJobByRequestId.get(req.id)));
  return { requests: rows, jobs };
}

export interface ApproveRejectParams {
  entityType: string;
  entityId: string;
  version: string;
}

/** POST /publications/<type>s/<id>/versions/<v>/approve. */
export async function approveRequest(params: ApproveRejectParams): Promise<void> {
  const { entityType, entityId, version } = params;
  await apiRequest(`/publications/${entityType}s/${entityId}/versions/${version}/approve`, { method: 'POST' });
}

export interface RejectParams extends ApproveRejectParams {
  reason: string;
}

/** POST /publications/<type>s/<id>/versions/<v>/reject с телом { reason }. */
export async function rejectRequest(params: RejectParams, t: TFunction = i18n.t): Promise<void> {
  const { entityType, entityId, version, reason } = params;
  await apiRequest(`/publications/${entityType}s/${entityId}/versions/${version}/reject`, {
    method: 'POST',
    body: { reason: reason || t('catalog.rejectDefaultReason') },
  });
}

/** POST /publications/<type>s/<id>/versions/<v>/retry. */
export async function retryRequest(params: ApproveRejectParams): Promise<void> {
  const { entityType, entityId, version } = params;
  await apiRequest(`/publications/${entityType}s/${entityId}/versions/${version}/retry`, { method: 'POST' });
}

export async function recoverRequest(row: PublicationRequestRow, prUrl: string | null, resumeCreatePr: boolean): Promise<void> {
  await apiRequest(`/publications/requests/${row.id}/jobs/${row.jobId}/recover`, {
    method: 'POST',
    body: { pr_url: prUrl, resume_create_pr: resumeCreatePr },
  });
}

/** Опции для фильтра статуса (порт statusOptions из Requests.jsx); label — i18n-ключ. */
export const STATUS_OPTIONS = [
  { value: 'pending_approval', labelKey: 'catalog.statusPendingApproval' },
  { value: 'approved', labelKey: 'catalog.statusApproved' },
  { value: 'publishing', labelKey: 'catalog.statusPublishing' },
  { value: 'published', labelKey: 'catalog.statusPublished' },
  { value: 'failed', labelKey: 'catalog.statusFailed' },
  { value: 'rejected', labelKey: 'catalog.statusRejected' },
] as const;
