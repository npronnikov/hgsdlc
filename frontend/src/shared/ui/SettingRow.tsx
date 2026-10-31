import type { ReactNode } from 'react';

interface SettingRowProps {
  label: ReactNode;
  hint?: ReactNode;
  required?: boolean;
  children: ReactNode;
}

export function SettingRow({ label, hint, required = false, children }: SettingRowProps): JSX.Element {
  return (
    <div
      style={{
        display: 'flex',
        alignItems: 'center',
        gap: 14,
        padding: '10px 12px',
        border: '1px solid var(--border)',
        borderRadius: 6,
        background: 'var(--surface)',
      }}
    >
      <div style={{ flex: '1 1 0%', minWidth: 0 }}>
        <div style={{ fontSize: 13, fontWeight: 500 }}>
          {label}
          {required ? (
            <span aria-hidden="true" style={{ color: '#ff4d4f', marginLeft: 4 }}>
              *
            </span>
          ) : null}
        </div>
        {hint && <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>{hint}</div>}
      </div>
      {children}
    </div>
  );
}
