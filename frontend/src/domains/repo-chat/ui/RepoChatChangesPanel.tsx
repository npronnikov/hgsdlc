import { Button, Empty, Spin, Tag } from 'antd';
import { CloseOutlined, DownloadOutlined, ReloadOutlined } from '@ant-design/icons';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { classifyDiff } from '../model';
import type { UseRepoChatChangesResult } from '../hooks';

const STATUS_COLORS: Record<string, string> = { A: 'green', M: 'blue', D: 'red', R: 'purple', C: 'purple', T: 'default' };

export interface RepoChatChangesPanelProps {
  changes: UseRepoChatChangesResult;
  onClose: () => void;
}

/** Изменения песочницы: список файлов, diff выбранного и выгрузка патча. */
export function RepoChatChangesPanel({ changes, onClose }: RepoChatChangesPanelProps): JSX.Element {
  const { t } = useTranslation();
  const lines = useMemo(() => classifyDiff(changes.diff ?? ''), [changes.diff]);

  return (
    <section className="repo-chat-changes" aria-label={t('repoChat.changes.title')}>
      <header className="repo-chat-changes-header">
        <span className="repo-chat-changes-title">
          {t('repoChat.changes.title')} <Tag>{changes.changes.length}</Tag>
        </span>
        <Button
          type="text"
          size="small"
          icon={<ReloadOutlined />}
          aria-label={t('repoChat.changes.reload')}
          onClick={changes.reload}
        />
        <Button
          size="small"
          icon={<DownloadOutlined />}
          loading={changes.downloading}
          disabled={changes.changes.length === 0}
          onClick={() => void changes.downloadPatch()}
        >
          {t('repoChat.changes.downloadPatch')}
        </Button>
        <Button type="text" size="small" icon={<CloseOutlined />} aria-label={t('repoChat.changes.close')} onClick={onClose} />
      </header>
      {changes.loading && changes.changes.length === 0 ? (
        <Spin size="small" />
      ) : changes.changes.length === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('repoChat.changes.empty')} />
      ) : (
        <ul className="repo-chat-changes-list">
          {changes.changes.map((change) => (
            <li key={change.path}>
              <button
                type="button"
                className={`repo-chat-change${changes.selectedPath === change.path ? ' is-selected' : ''}`}
                title={change.old_path ? `${change.old_path} → ${change.path}` : change.path}
                onClick={() => changes.select(changes.selectedPath === change.path ? null : change.path)}
              >
                <Tag color={STATUS_COLORS[change.status] ?? 'default'} className="repo-chat-change-status">
                  {change.status}
                </Tag>
                <span className="repo-chat-change-path mono">{change.path}</span>
                {change.additions != null && (
                  <span className="repo-chat-change-stat">
                    <span className="is-add">+{change.additions}</span>
                    {' '}
                    <span className="is-remove">−{change.deletions ?? 0}</span>
                  </span>
                )}
              </button>
            </li>
          ))}
        </ul>
      )}
      {changes.selectedPath && (
        <div className="repo-chat-diff" aria-label={t('repoChat.changes.diffFor', { path: changes.selectedPath })}>
          {changes.diffLoading ? (
            <Spin size="small" />
          ) : (
            <pre className="mono">
              {lines.map((line, index) => (
                <div key={index} className={`repo-chat-diff-line is-${line.kind}`}>{line.text || ' '}</div>
              ))}
            </pre>
          )}
        </div>
      )}
      <p className="repo-chat-changes-note">{t('repoChat.changes.note')}</p>
    </section>
  );
}
