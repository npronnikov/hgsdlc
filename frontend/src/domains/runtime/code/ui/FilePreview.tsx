import { useEffect, useState } from 'react';
import { Alert, Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import { MarkdownPreview, MermaidBlock } from '@shared/index';
import { dbmlToMermaid } from '../model/dbmlToMermaid';
import type { DataSourceAdapter } from '../model/types';

const IMAGE_EXTENSIONS = new Set(['png', 'jpg', 'jpeg', 'gif', 'webp', 'svg']);

function extensionOf(path?: string | null): string {
  if (!path) return '';
  const dot = path.lastIndexOf('.');
  if (dot < 0 || dot === path.length - 1) return '';
  return path.slice(dot + 1).toLowerCase();
}

export type PreviewKind = 'markdown' | 'mermaid' | 'dbml' | 'image';

/**
 * Determines which preview renderer (if any) applies to a file path, based on its
 * extension. Returns null when the file has no preview support — callers use this to
 * decide whether to show the Preview tab at all.
 */
export function previewKindForPath(path?: string | null): PreviewKind | null {
  const ext = extensionOf(path);
  if (ext === 'md' || ext === 'markdown') return 'markdown';
  if (ext === 'mmd' || ext === 'mermaid') return 'mermaid';
  if (ext === 'dbml') return 'dbml';
  if (IMAGE_EXTENSIONS.has(ext)) return 'image';
  return null;
}

interface ImagePreviewProps {
  path: string;
  dataSource: DataSourceAdapter;
}

function ImagePreview({ path, dataSource }: ImagePreviewProps): JSX.Element {
  const { t } = useTranslation();
  const [blobUrl, setBlobUrl] = useState<string | null>(null);
  const [error, setError] = useState('');

  useEffect(() => {
    let cancelled = false;
    let currentUrl: string | null = null;
    setError('');
    setBlobUrl(null);
    if (typeof dataSource?.loadRaw !== 'function') {
      setError(t('code.previewNoLoadRaw'));
      return undefined;
    }
    const loadRaw = dataSource.loadRaw;
    // Оборачиваем вызов в Promise.resolve().then(...), чтобы синхронный throw внутри
    // loadRaw (например, если он отсутствует/сломан) превращался в отклонённый промис
    // и ловился .catch, а не падал синхронно в effect и не ронял всё приложение через
    // top-level ErrorBoundary.
    Promise.resolve()
      .then(() => loadRaw(path))
      .then((blob: Blob) => {
        if (cancelled) return;
        currentUrl = URL.createObjectURL(blob);
        setBlobUrl(currentUrl);
      })
      .catch((err: unknown) => {
        if (!cancelled) setError((err as Error)?.message || t('code.failedToLoadImage'));
      });
    return () => {
      cancelled = true;
      if (currentUrl) URL.revokeObjectURL(currentUrl);
    };
  }, [path, dataSource, t]);

  if (error) {
    return <Alert type="error" showIcon message={t('code.previewError')} description={error} />;
  }
  if (!blobUrl) {
    return <Spin />;
  }
  return <img src={blobUrl} alt={path} style={{ maxWidth: '100%', maxHeight: '100%', objectFit: 'contain' }} />;
}

interface TextBasedPreviewProps {
  path: string;
  kind: PreviewKind;
  dataSource: DataSourceAdapter;
  suppliedContent?: string;
}

function TextBasedPreview({ path, kind, dataSource, suppliedContent }: TextBasedPreviewProps): JSX.Element | null {
  const { t } = useTranslation();
  const [loadedContent, setContent] = useState<string | null>(null);
  const content = suppliedContent ?? loadedContent;
  const [error, setError] = useState('');

  useEffect(() => {
    if (suppliedContent !== undefined) return;
    let cancelled = false;
    setError('');
    setContent(null);
    dataSource
      .loadFile(path)
      .then((data) => {
        if (!cancelled) setContent(data?.content ?? '');
      })
      .catch((err: unknown) => {
        if (!cancelled) setError((err as Error)?.message || t('code.failedToLoadFile'));
      });
    return () => {
      cancelled = true;
    };
  }, [path, dataSource, t, suppliedContent]);

  if (error && suppliedContent === undefined) {
    return <Alert type="error" showIcon message={t('code.previewError')} description={error} />;
  }
  if (content == null) {
    return <Spin />;
  }
  if (kind === 'markdown') {
    return <MarkdownPreview markdown={content} />;
  }
  if (kind === 'mermaid') {
    return <MermaidBlock chart={content} />;
  }
  if (kind === 'dbml') {
    try {
      const { chart, warnings } = dbmlToMermaid(content);
      return (
        <div>
          {warnings.length > 0 && (
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 8 }}
              message={t('code.dbmlSkipped')}
              description={warnings.join(' ')}
            />
          )}
          <MermaidBlock chart={chart} />
        </div>
      );
    } catch (err) {
      return (
        <Alert
          type="error"
          showIcon
          message={t('code.previewError')}
          description={(err as Error)?.message || t('code.invalidDbml')}
        />
      );
    }
  }
  return null;
}

interface FilePreviewProps {
  path: string;
  dataSource: DataSourceAdapter;
  content?: string;
}

/**
 * Dispatches to the right renderer for a file's preview tab, based on its extension:
 * markdown+mermaid fences, standalone .mmd/.mermaid, .dbml (converted to a mermaid
 * erDiagram), and raster/vector images rendered via a blob-backed <img>.
 */
export default function FilePreview({ path, dataSource, content }: FilePreviewProps): JSX.Element | null {
  const { t } = useTranslation();
  if (!dataSource) {
    return (
      <Alert
        type="warning"
        showIcon
        message={t('code.previewUnavailable')}
        description={t('code.noDataSource')}
      />
    );
  }
  const kind = previewKindForPath(path);
  if (!kind) {
    return null;
  }
  if (kind === 'image') {
    return <ImagePreview path={path} dataSource={dataSource} />;
  }
  return <TextBasedPreview path={path} kind={kind} dataSource={dataSource} suppliedContent={content} />;
}
