import { useEffect, useState } from 'react';
import { Alert, Spin } from 'antd';
import MarkdownPreview from '../MarkdownPreview.jsx';
import MermaidBlock from './MermaidBlock.jsx';
import { dbmlToMermaid } from './dbmlToMermaid.js';

const IMAGE_EXTENSIONS = new Set(['png', 'jpg', 'jpeg', 'gif', 'webp', 'svg']);

function extensionOf(path) {
  if (!path) return '';
  const dot = path.lastIndexOf('.');
  if (dot < 0 || dot === path.length - 1) return '';
  return path.slice(dot + 1).toLowerCase();
}

/**
 * Determines which preview renderer (if any) applies to a file path, based on its
 * extension. Returns null when the file has no preview support — callers use this to
 * decide whether to show the Preview tab at all.
 */
export function previewKindForPath(path) {
  const ext = extensionOf(path);
  if (ext === 'md' || ext === 'markdown') return 'markdown';
  if (ext === 'mmd' || ext === 'mermaid') return 'mermaid';
  if (ext === 'dbml') return 'dbml';
  if (IMAGE_EXTENSIONS.has(ext)) return 'image';
  return null;
}

function ImagePreview({ path, dataSource }) {
  const [blobUrl, setBlobUrl] = useState(null);
  const [error, setError] = useState('');

  useEffect(() => {
    let cancelled = false;
    let currentUrl = null;
    setError('');
    setBlobUrl(null);
    if (typeof dataSource?.loadRaw !== 'function') {
      setError('Preview is not available for this data source (loadRaw is missing)');
      return undefined;
    }
    // Оборачиваем вызов в Promise.resolve().then(...), чтобы синхронный throw внутри
    // loadRaw (например, если он отсутствует/сломан) превращался в отклонённый промис
    // и ловился .catch, а не падал синхронно в effect и не ронял всё приложение через
    // top-level ErrorBoundary.
    Promise.resolve().then(() => dataSource.loadRaw(path)).then((blob) => {
      if (cancelled) return;
      currentUrl = URL.createObjectURL(blob);
      setBlobUrl(currentUrl);
    }).catch((err) => {
      if (!cancelled) setError(err?.message || 'Failed to load image');
    });
    return () => {
      cancelled = true;
      if (currentUrl) URL.revokeObjectURL(currentUrl);
    };
  }, [path, dataSource]);

  if (error) {
    return <Alert type="error" showIcon message="Preview error" description={error} />;
  }
  if (!blobUrl) {
    return <Spin />;
  }
  return <img src={blobUrl} alt={path} style={{ maxWidth: '100%', maxHeight: '100%', objectFit: 'contain' }} />;
}

function TextBasedPreview({ path, kind, dataSource }) {
  const [content, setContent] = useState(null);
  const [error, setError] = useState('');

  useEffect(() => {
    let cancelled = false;
    setError('');
    setContent(null);
    dataSource.loadFile(path).then((data) => {
      if (!cancelled) setContent(data?.content ?? '');
    }).catch((err) => {
      if (!cancelled) setError(err?.message || 'Failed to load file');
    });
    return () => { cancelled = true; };
  }, [path, dataSource]);

  if (error) {
    return <Alert type="error" showIcon message="Preview error" description={error} />;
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
              message="Some DBML constructs were skipped"
              description={warnings.join(' ')}
            />
          )}
          <MermaidBlock chart={chart} />
        </div>
      );
    } catch (err) {
      return <Alert type="error" showIcon message="Preview error" description={err?.message || 'Invalid DBML'} />;
    }
  }
  return null;
}

/**
 * Dispatches to the right renderer for a file's preview tab, based on its extension:
 * markdown+mermaid fences, standalone .mmd/.mermaid, .dbml (converted to a mermaid
 * erDiagram), and raster/vector images rendered via a blob-backed <img>.
 */
export default function FilePreview({ path, dataSource }) {
  if (!dataSource) {
    return <Alert type="warning" showIcon message="Preview unavailable" description="No data source available" />;
  }
  const kind = previewKindForPath(path);
  if (!kind) {
    return null;
  }
  if (kind === 'image') {
    return <ImagePreview path={path} dataSource={dataSource} />;
  }
  return <TextBasedPreview path={path} kind={kind} dataSource={dataSource} />;
}
