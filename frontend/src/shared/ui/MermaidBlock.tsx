import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';

/**
 * Перенос frontend/src/components/code/MermaidBlock.jsx. Рендер одной mermaid-диаграммы
 * из исходного текста. Общий для MarkdownPreview (fenced ```mermaid), .mmd/.mermaid
 * превью и DBML→mermaid превью. Лежит в shared, т.к. 2+ домена (catalog/code/gate).
 */

type MermaidModule = {
  initialize: (config: Record<string, unknown>) => void;
  setParseErrorHandler?: (handler: (err: unknown) => void) => void;
  render: (id: string, chart: string) => Promise<{ svg: string; bindFunctions?: (el: HTMLElement) => void }>;
};

let mermaidModulePromise: Promise<MermaidModule> | null = null;
let mermaidConfigured = false;

function formatMermaidError(error: unknown, t: (key: string) => string): string {
  const raw = error instanceof Error ? error.message : String(error ?? t('mermaid.unknownError'));
  if (/syntax error in text/i.test(raw)) {
    return t('mermaid.syntaxError');
  }
  return raw;
}

async function getMermaid(): Promise<MermaidModule> {
  if (!mermaidModulePromise) {
    mermaidModulePromise = import('mermaid').then(
      (module: typeof import('mermaid') & { default?: MermaidModule }) => {
        const resolved = (module.default ?? (module as unknown as MermaidModule));
        return resolved;
      },
      (error: unknown) => {
        // Сбрасываем кэш, чтобы следующий рендер мог повторить импорт, а не
        // оставаться навсегда на rejected-промисе (transient-сбой загрузки чанка
        // или устаревший чанк mermaid после редеплоя — тот же класс ошибки, что
        // ловит lazyWithRetry в routes.tsx, но здесь локальный кэш модуля).
        mermaidModulePromise = null;
        throw error;
      },
    );
  }
  const mermaid = await mermaidModulePromise;
  if (!mermaidConfigured) {
    mermaid.initialize({
      startOnLoad: false,
      theme: 'default',
      securityLevel: 'loose',
      suppressErrorRendering: true,
    });
    // Keep parser errors local to the component; do not render global Mermaid error output.
    mermaid.setParseErrorHandler?.(() => {});
    mermaidConfigured = true;
  }
  return mermaid;
}

export interface MermaidBlockProps {
  chart: string;
}

export function MermaidBlock({ chart }: MermaidBlockProps): JSX.Element {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const { t } = useTranslation();
  const [error, setError] = useState('');

  useEffect(() => {
    let cancelled = false;

    const renderChart = async (): Promise<void> => {
      if (!containerRef.current) {
        return;
      }
      containerRef.current.innerHTML = '';
      setError('');
      try {
        const mermaid = await getMermaid();
        const id = `code-mermaid-${Date.now()}-${Math.random().toString(16).slice(2)}`;
        const { svg, bindFunctions } = await mermaid.render(id, chart);
        if (cancelled || !containerRef.current) {
          return;
        }
        containerRef.current.innerHTML = svg;
        if (typeof bindFunctions === 'function') {
          bindFunctions(containerRef.current);
        }
      } catch (err) {
        if (cancelled) {
          return;
        }
        setError(formatMermaidError(err, t));
      }
    };

    void renderChart();
    return () => {
      cancelled = true;
    };
  }, [chart, t]);

  if (error) {
    return (
      <div className="human-gate-mermaid-error">
        <pre className="frontmatter-block" style={{ marginBottom: 8 }}>{chart}</pre>
        <p className="human-gate-mermaid-error-text">{error}</p>
      </div>
    );
  }

  return <div ref={containerRef} className="human-gate-mermaid" />;
}
