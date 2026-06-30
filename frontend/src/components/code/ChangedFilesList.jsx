import { Empty, Tooltip } from 'antd';
import { changeStatusMeta, formatChangeStat } from '../../utils/codeReview.js';

// Bitbucket-style list of changed files with status glyph and +/- stat badge.
export default function ChangedFilesList({ changes, selectedPath, onSelect }) {
  if (!changes || changes.length === 0) {
    return (
      <div style={{ display: 'grid', placeItems: 'center', height: '100%' }}>
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No changes" />
      </div>
    );
  }
  return (
    <div className="code-changed-files" style={{ overflow: 'auto', height: '100%' }}>
      {changes.map((change) => {
        const meta = changeStatusMeta(change.status);
        const stat = formatChangeStat(change);
        const active = change.path === selectedPath;
        return (
          <button
            type="button"
            key={change.path}
            onClick={() => onSelect(change.path)}
            title={change.path}
            style={{
              display: 'flex',
              alignItems: 'center',
              gap: 8,
              width: '100%',
              border: 'none',
              background: active ? 'var(--surface-hover, rgba(22,119,255,0.10))' : 'transparent',
              borderLeft: active ? '2px solid #1677ff' : '2px solid transparent',
              padding: '4px 8px',
              cursor: 'pointer',
              textAlign: 'left',
              fontSize: 13,
            }}
          >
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
              className="mono"
              style={{
                flex: 1,
                overflow: 'hidden',
                textOverflow: 'ellipsis',
                whiteSpace: 'nowrap',
                color: meta?.color,
                textDecoration: change.status === 'deleted' ? 'line-through' : 'none',
              }}
            >
              {change.path}
            </span>
            {stat && (
              <span style={{ flexShrink: 0, fontSize: 11, color: 'var(--text-secondary, #8c8c8c)' }}>
                {stat}
              </span>
            )}
          </button>
        );
      })}
    </div>
  );
}
