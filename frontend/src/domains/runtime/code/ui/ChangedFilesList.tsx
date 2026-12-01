import { Empty, Tag, Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import { baseName, changeStatusMeta, formatChangeStat } from '../model/codeReview';
import { changedFilePackage } from '../model/changedFilesTree';
import type { CodeChange, CodeRepositoryGroup } from '../model/types';

interface ChangedFilesListProps {
  changes?: CodeChange[] | null;
  repositoryGroups?: CodeRepositoryGroup[] | null;
  selectedPath?: string | null;
  onSelect?: (path: string) => void;
  dirtyPaths?: Set<string> | null;
  actionPaths?: Set<string> | null;
}

// Bitbucket-style list of changed files with status glyph and +/- stat badge.
// `dirtyPaths` (optional Set) — файлы с несохранёнными правками в буфере; помечаются точкой.
// `actionPaths` (optional Set) — файлы, где гейт ждёт действия человека; подсвечиваются (акцентная
// полоса + жирное имя + ведущий маркер), чтобы выделяться на фоне остальных изменений.
export default function ChangedFilesList({
  changes,
  repositoryGroups,
  selectedPath,
  onSelect,
  dirtyPaths,
  actionPaths,
}: ChangedFilesListProps): JSX.Element {
  const { t } = useTranslation();
  if (!changes || changes.length === 0) {
    return (
      <div style={{ display: 'grid', placeItems: 'center', height: '100%' }}>
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('code.noChanges')} />
      </div>
    );
  }
  const groups =
    Array.isArray(repositoryGroups) && repositoryGroups.length > 0
      ? repositoryGroups
      : [{ alias: '', changes }];
  const grouped = groups.length > 1 || Boolean(groups[0]?.alias);
  return (
    <div className="code-changed-files" style={{ overflow: 'auto', height: '100%' }}>
      {groups.map((group) => (
        <div key={group.alias || 'changes'}>
          {grouped && (
            <div
              className="mono"
              style={{
                padding: '6px 8px 4px',
                fontSize: 11,
                color: 'var(--text-muted)',
                borderTop: '1px solid var(--border)',
                borderBottom: '1px solid var(--border)',
                background: 'var(--surface)',
              }}
            >
              {group.alias || t('code.workspaceFallback')}
            </div>
          )}
          {(group.changes || []).map((change) => {
            const meta = changeStatusMeta(change.status, t);
            const stat = formatChangeStat(change, t);
            const active = change.path === selectedPath;
            const dirty = !!dirtyPaths && dirtyPaths.has(change.path);
            const action = !!actionPaths && actionPaths.has(change.path);
            const alias = change.repo_alias || group.alias || '';
            const slashPrefix = alias ? `${alias}/` : '';
            const displayPath = change.repo_path
              || (grouped && slashPrefix && change.path.startsWith(slashPrefix)
                ? change.path.slice(slashPrefix.length)
                : change.path);
            // Вид строки: слева имя файла, справа package (каталог-происхождение).
            // Полный displayPath остаётся в DOM скрытым span'ом — текстовые запросы
            // существующих тестов и автоматизации продолжают работать без правок.
            const fileName = baseName(displayPath);
            const filePackage = changedFilePackage(change, group.alias || '');
            return (
              <button
                type="button"
                key={`${change.repo_alias || group.alias || 'workspace'}:${change.path}`}
                onClick={() => onSelect?.(change.path)}
                title={change.path}
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  gap: 8,
                  width: '100%',
                  minWidth: 0,
                  boxSizing: 'border-box',
                  border: 'none',
                  background: active
                    ? 'var(--surface-hover, rgba(22,119,255,0.10))'
                    : (action ? 'rgba(82,196,26,0.08)' : 'transparent'),
                  borderLeft: active
                    ? '2px solid #1677ff'
                    : (action ? '2px solid #52c41a' : '2px solid transparent'),
                  padding: '4px 8px',
                  cursor: 'pointer',
                  textAlign: 'left',
                  fontSize: 13,
                }}
              >
                {action && (
                  <Tooltip title={t('code.waitsYourAction')}>
                    <span
                      data-testid="action-badge"
                      style={{
                        flexShrink: 0,
                        width: 6,
                        height: 6,
                        borderRadius: '50%',
                        background: '#52c41a',
                        boxShadow: '0 0 0 2px rgba(82,196,26,0.25)',
                      }}
                    />
                  </Tooltip>
                )}
                <Tooltip title={meta?.label}>
                  <span
                    style={{
                      flexShrink: 0,
                      width: 16,
                      textAlign: 'center',
                      fontWeight: 600,
                      color: meta?.color,
                    }}
                  >
                    {meta?.short}
                  </span>
                </Tooltip>
                <span
                  className="mono code-changed-file-name"
                  style={{
                    color: meta?.color,
                    fontWeight: action ? 600 : 400,
                    textDecoration: change.status === 'deleted' ? 'line-through' : 'none',
                  }}
                >
                  {fileName}
                </span>
                {filePackage && (
                  <span className="mono code-changed-file-package" title={filePackage}>
                    {filePackage}
                  </span>
                )}
                {change.produced && (
                  <Tooltip title={t('code.producedArtifactHint')}>
                    <Tag color="purple" style={{ flexShrink: 0, marginInlineEnd: 0, lineHeight: '16px' }}>
                      {t('code.artifactTag')}
                    </Tag>
                  </Tooltip>
                )}
                {dirty && (
                  <Tooltip title={t('code.dirtyEditsHint')}>
                    <span
                      data-testid="dirty-badge"
                      style={{ flexShrink: 0, width: 8, height: 8, borderRadius: '50%', background: '#faad14' }}
                    />
                  </Tooltip>
                )}
                {stat && (
                  <span style={{ flexShrink: 0, fontSize: 11, color: 'var(--text-secondary, #8c8c8c)' }}>
                    {stat}
                  </span>
                )}
                {displayPath !== fileName && (
                  <span className="code-changed-file-path" aria-hidden="true">{displayPath}</span>
                )}
              </button>
            );
          })}
        </div>
      ))}
    </div>
  );
}
