import { lazy, Suspense, useEffect, useState } from 'react';
import { Alert, Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import { MarkdownPreview, MermaidBlock } from '@shared/index';
import { lazyWithRetry } from '@shared/lib/lazyWithRetry';
import type { DataSourceAdapter, FileRevisionContext } from '../model/types';
import type { DesignReviewInteraction } from './designReviewInteraction';

const DbmlPreview = lazyWithRetry(() => import('./DbmlPreview'));
// HTML preview is optional to the review workflow. A failed chunk must not reload the gate.
const DesignReviewWorkbench = lazy(() => import('./DesignReviewWorkbench').catch((error: unknown) => ({
  default: function DesignReviewLoadError() {
    const { t } = useTranslation();
    return <Alert type="error" showIcon message={t('designReview.loadFailed')}
      description={error instanceof Error ? error.message : String(error)} />;
  },
})));

const IMAGE_EXTENSIONS = new Set(['png', 'jpg', 'jpeg', 'gif', 'webp']);

function extensionOf(path?: string | null): string {
  if (!path) return '';
  const dot = path.lastIndexOf('.');
  if (dot < 0 || dot === path.length - 1) return '';
  return path.slice(dot + 1).toLowerCase();
}

export type PreviewKind = 'markdown' | 'mermaid' | 'dbml' | 'image' | 'html' | 'svg';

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
  if (ext === 'svg') return 'svg';
  if (IMAGE_EXTENSIONS.has(ext)) return 'image';
  if (ext === 'html' || ext === 'htm') return 'html';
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
  return <img src={blobUrl} alt={path} style={{ display: 'block', maxWidth: '100%', maxHeight: '100%', objectFit: 'contain' }} />;
}

interface TextBasedPreviewProps {
  path: string;
  kind: PreviewKind;
  dataSource: DataSourceAdapter;
  suppliedContent?: string;
  repositoryAlias?: string | null;
  revision?: FileRevisionContext;
  workingTree?: boolean;
  interaction?: DesignReviewInteraction;
  navigationPaths?: readonly string[];
  onSelectPath?: (path: string) => void;
}

const NO_NAVIGATION_PATHS: readonly string[] = [];

function TextBasedPreview({ path, kind, dataSource, suppliedContent, repositoryAlias, revision, workingTree, interaction,
  navigationPaths = NO_NAVIGATION_PATHS, onSelectPath }: TextBasedPreviewProps): JSX.Element | null {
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
    return (
      <Suspense fallback={<Spin />}>
        <DbmlPreview content={content} />
      </Suspense>
    );
  }
  if (kind === 'html') {
    return (
      <Suspense fallback={<Spin />}>
        <DesignReviewWorkbench workspace={{ path, content, dataSource, repositoryAlias, revision, workingTree, interaction, navigationPaths, onSelectPath }} />
      </Suspense>
    );
  }
  return null;
}

interface FilePreviewProps {
  path: string;
  dataSource: DataSourceAdapter;
  content?: string;
  repositoryAlias?: string | null;
  revision?: FileRevisionContext;
  workingTree?: boolean;
  interaction?: DesignReviewInteraction;
  navigationPaths?: readonly string[];
  onSelectPath?: (path: string) => void;
}

/**
 * Dispatches to the right renderer for a file's preview tab, based on its extension:
 * markdown+mermaid fences, standalone .mmd/.mermaid, .dbml (converted to a mermaid
 * erDiagram), and raster/vector images rendered via a blob-backed <img>.
 */
export default function FilePreview({ path, dataSource, content, repositoryAlias, revision, workingTree, interaction,
  navigationPaths, onSelectPath }: FilePreviewProps): JSX.Element | null {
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
  if (kind === 'svg') {
    return <Suspense fallback={<Spin />}>
      <DesignReviewWorkbench key={path} workspace={{ path, content: content ?? '', format: 'svg', dataSource,
        repositoryAlias, revision, workingTree, interaction, navigationPaths: NO_NAVIGATION_PATHS }} />
    </Suspense>;
  }
  return <TextBasedPreview key={path} path={path} kind={kind} dataSource={dataSource} suppliedContent={content}
    repositoryAlias={repositoryAlias} revision={revision} workingTree={workingTree} interaction={interaction} navigationPaths={navigationPaths} onSelectPath={onSelectPath} />;
}
