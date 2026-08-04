/**
 * SettingSection / SettingRow / SettingRowExpanded — state-less примитивы.
 * Дословный порт из pages/Settings.jsx (внутренние функции-обёртки).
 */

import type { ReactNode } from 'react';

interface SettingSectionProps {
  title: string;
  desc?: string;
  children: ReactNode;
  last?: boolean;
  extra?: ReactNode;
}

export function SettingSection({ title, desc, children, last, extra }: SettingSectionProps): JSX.Element {
  return (
    <div
      style={{
        marginBottom: last ? 0 : 28,
        paddingBottom: last ? 0 : 24,
        borderBottom: last ? 'none' : '1px solid var(--border)',
      }}
    >
      <div
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 12,
          flexWrap: 'wrap',
          marginBottom: 4,
        }}
      >
        <h3 style={{ margin: 0, fontSize: 14, fontWeight: 600 }}>{title}</h3>
        {extra}
      </div>
      {desc && (
        <p style={{ margin: '0 0 14px', color: 'var(--text-muted)', fontSize: 12.5 }}>{desc}</p>
      )}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>{children}</div>
    </div>
  );
}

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

interface SettingRowExpandedProps {
  label: ReactNode;
  hint?: ReactNode;
  action?: ReactNode;
  children: ReactNode;
}

export function SettingRowExpanded({
  label,
  hint,
  action,
  children,
}: SettingRowExpandedProps): JSX.Element {
  return (
    <div
      style={{
        padding: '10px 12px',
        border: '1px solid var(--border)',
        borderRadius: 6,
        background: 'var(--surface)',
      }}
    >
      <div
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'flex-start',
          marginBottom: 10,
        }}
      >
        <div>
          <div style={{ fontSize: 13, fontWeight: 500 }}>{label}</div>
          {hint && <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>{hint}</div>}
        </div>
        {action}
      </div>
      {children}
    </div>
  );
}
