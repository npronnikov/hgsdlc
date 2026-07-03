import { describe, it, expect, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import MermaidBlock from './MermaidBlock.jsx';

const renderMock = vi.fn();
vi.mock('mermaid', () => ({
  default: {
    initialize: vi.fn(),
    setParseErrorHandler: vi.fn(),
    render: (...args) => renderMock(...args),
  },
}));

describe('MermaidBlock', () => {
  it('рендерит SVG, полученный от mermaid.render', async () => {
    renderMock.mockResolvedValue({ svg: '<svg data-testid="mermaid-svg"></svg>', bindFunctions: undefined });
    const { container } = render(<MermaidBlock chart="graph TD; A-->B;" />);
    await waitFor(() => {
      expect(container.querySelector('[data-testid="mermaid-svg"]')).not.toBeNull();
    });
  });

  it('показывает локальную ошибку без падения компонента при синтаксической ошибке', async () => {
    renderMock.mockRejectedValue(new Error('Parse error: syntax error in text'));
    render(<MermaidBlock chart="not a diagram" />);
    await waitFor(() => {
      expect(screen.getByText(/Mermaid syntax error/i)).toBeInTheDocument();
    });
  });
});
