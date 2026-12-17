/**
 * useRequests — хук состояния страницы publication requests.
 * Порт дословный state-машины из frontend/src/pages/Requests.jsx:
 *   - load(): запросы + jobs, merge → rows; truncate by search;
 *   - stats: total/pending/publishing/failed/published;
 *   - approve/reject/retry — атомарные мутации с перезагрузкой списка;
 *   - reject-modal локально (target + reason).
 */

import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useAuth, canViewPublicationQueue, message } from '@shared/index';
import {
  approveRequest,
  listRequests,
  rejectRequest,
  retryRequest,
  recoverRequest,
  type PublicationRequestRow,
} from '../api/requestsApi';

function normalizeSearch(value: string): string {
  return String(value || '').trim().toLowerCase();
}

export interface UseRequestsResult {
  canModerate: boolean;
  loading: boolean;
  rows: PublicationRequestRow[];
  stats: {
    total: number;
    pendingApproval: number;
    publishing: number;
    failed: number;
    published: number;
  };
  // filters
  statusFilter: string | null;
  setStatusFilter: (v: string | null) => void;
  searchText: string;
  setSearchText: (v: string) => void;
  // mutations
  reload: () => Promise<void>;
  approve: (row: PublicationRequestRow) => Promise<void>;
  retry: (row: PublicationRequestRow) => Promise<void>;
  recover: (row: PublicationRequestRow, prUrl: string | null, resumeCreatePr: boolean) => Promise<void>;
  // reject modal
  rejectModalOpen: boolean;
  rejectTarget: PublicationRequestRow | null;
  rejectReason: string;
  setRejectReason: (v: string) => void;
  openRejectDialog: (row: PublicationRequestRow) => void;
  closeRejectDialog: () => void;
  confirmReject: () => Promise<void>;
}

export function useRequests(): UseRequestsResult {
  const { t } = useTranslation();
  const { user } = useAuth();
  const canModerate = canViewPublicationQueue(user);

  const [loading, setLoading] = useState(false);
  const [statusFilter, setStatusFilter] = useState<string | null>('pending_approval');
  const [searchText, setSearchText] = useState('');
  const [allRows, setAllRows] = useState<PublicationRequestRow[]>([]);
  const [rejectModalOpen, setRejectModalOpen] = useState(false);
  const [rejectTarget, setRejectTarget] = useState<PublicationRequestRow | null>(null);
  const [rejectReason, setRejectReason] = useState('');

  const load = useCallback(async (): Promise<void> => {
    if (!canModerate) {
      setAllRows([]);
      return;
    }
    setLoading(true);
    try {
      const { requests } = await listRequests(statusFilter);
      setAllRows(requests);
    } catch (err) {
      message.errorFrom(err, t('catalog.requestsLoadFailed'));
    } finally {
      setLoading(false);
    }
  }, [canModerate, statusFilter, t]);

  useEffect(() => {
    void load();
  }, [load]);

  const rows = useMemo(() => {
    const query = normalizeSearch(searchText);
    if (!query) return allRows;
    return allRows.filter((row) => {
      const haystack = [
        row.entityType,
        row.entityId,
        row.version,
        row.canonicalName,
        row.author,
        row.status,
        row.jobStatus ?? '',
        row.branchName ?? '',
        row.commitSha ?? '',
      ].join(' ').toLowerCase();
      return haystack.includes(query);
    });
  }, [allRows, searchText]);

  const stats = useMemo(() => {
    const byStatus = rows.reduce<Record<string, number>>((acc, row) => {
      const key = row.status || 'unknown';
      acc[key] = (acc[key] ?? 0) + 1;
      return acc;
    }, {});
    return {
      total: rows.length,
      pendingApproval: byStatus.pending_approval ?? 0,
      publishing: byStatus.publishing ?? 0,
      failed: byStatus.failed ?? 0,
      published: byStatus.published ?? 0,
    };
  }, [rows]);

  const reload = useCallback(async (): Promise<void> => {
    await load();
  }, [load]);

  const approve = useCallback(async (row: PublicationRequestRow): Promise<void> => {
    try {
      await approveRequest({ entityType: row.entityType, entityId: row.entityId, version: row.version });
      message.success(t('catalog.requestApproved'));
      await load();
    } catch (err) {
      message.errorFrom(err, t('catalog.requestApproveFailed'));
    }
  }, [load, t]);

  const retry = useCallback(async (row: PublicationRequestRow): Promise<void> => {
    try {
      await retryRequest({ entityType: row.entityType, entityId: row.entityId, version: row.version });
      message.success(t('catalog.retryStarted'));
      await load();
    } catch (err) {
      message.errorFrom(err, t('catalog.retryFailed'));
    }
  }, [load, t]);

  const recover = useCallback(async (row: PublicationRequestRow, prUrl: string | null, resumeCreatePr: boolean) => {
    try {
      await recoverRequest(row, prUrl, resumeCreatePr);
      message.success(t('catalog.retryStarted'));
    } catch (err) {
      message.errorFrom(err, t('catalog.retryFailed'));
    } finally {
      await load();
    }
  }, [load, t]);

  const openRejectDialog = useCallback((row: PublicationRequestRow): void => {
    setRejectTarget(row);
    setRejectReason('');
    setRejectModalOpen(true);
  }, []);

  const closeRejectDialog = useCallback((): void => {
    setRejectModalOpen(false);
    setRejectTarget(null);
    setRejectReason('');
  }, []);

  const confirmReject = useCallback(async (): Promise<void> => {
    if (!rejectTarget) return;
    try {
      await rejectRequest({
        entityType: rejectTarget.entityType,
        entityId: rejectTarget.entityId,
        version: rejectTarget.version,
        reason: rejectReason.trim(),
      }, t);
      message.success(t('catalog.requestRejected'));
      closeRejectDialog();
      await load();
    } catch (err) {
      message.errorFrom(err, t('catalog.requestRejectFailed'));
    }
  }, [closeRejectDialog, load, rejectReason, rejectTarget, t]);

  return {
    canModerate,
    loading,
    rows,
    stats,
    statusFilter,
    setStatusFilter,
    searchText,
    setSearchText,
    reload,
    approve,
    retry,
    recover,
    rejectModalOpen,
    rejectTarget,
    rejectReason,
    setRejectReason,
    openRejectDialog,
    closeRejectDialog,
    confirmReject,
  };
}
