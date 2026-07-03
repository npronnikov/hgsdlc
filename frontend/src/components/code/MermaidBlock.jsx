import { useEffect, useRef, useState } from 'react';

let mermaidModulePromise = null;
let mermaidConfigured = false;

function formatMermaidError(error) {
  const raw = error instanceof Error ? error.message : String(error ?? 'Unknown Mermaid error');
  if (/syntax error in text/i.test(raw)) {
    return 'Mermaid syntax error. Check diagram definition.';
  }
  return raw;
}

async function getMermaid() {
  if (!mermaidModulePromise) {
    mermaidModulePromise = import('mermaid').then((module) => module.default);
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
    mermaid.setParseErrorHandler(() => {});
    mermaidConfigured = true;
  }
  return mermaid;
}

/**
 * Renders a single Mermaid diagram from its source text. Shared by MarkdownPreview
 * (fenced ```mermaid blocks), standalone .mmd/.mermaid file preview and DBML→mermaid
 * preview, so it lives independently of the markdown renderer.
 */
export default function MermaidBlock({ chart }) {
  const containerRef = useRef(null);
  const [error, setError] = useState('');

  useEffect(() => {
    let cancelled = false;

    const renderChart = async () => {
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
        setError(formatMermaidError(err));
      }
    };

    void renderChart();
    return () => {
      cancelled = true;
    };
  }, [chart]);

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
