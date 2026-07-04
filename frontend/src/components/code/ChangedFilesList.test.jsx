import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent, within } from '@testing-library/react';
import ChangedFilesList from './ChangedFilesList.jsx';

const changes = [
  { path: 'a.js', status: 'modified' },
  { path: 'b.js', status: 'modified' },
];

describe('ChangedFilesList', () => {
  it('зовёт onSelect с путём файла по клику', () => {
    const onSelect = vi.fn();
    render(<ChangedFilesList changes={changes} selectedPath={null} onSelect={onSelect} />);
    fireEvent.click(screen.getByText('a.js'));
    expect(onSelect).toHaveBeenCalledWith('a.js');
  });

  it('показывает бейдж несохранённых правок только для файлов из dirtyPaths', () => {
    render(
      <ChangedFilesList
        changes={changes}
        selectedPath={null}
        onSelect={() => {}}
        dirtyPaths={new Set(['a.js'])}
      />
    );
    const rowA = screen.getByText('a.js').closest('button');
    const rowB = screen.getByText('b.js').closest('button');
    expect(within(rowA).queryByTestId('dirty-badge')).toBeInTheDocument();
    expect(within(rowB).queryByTestId('dirty-badge')).toBeNull();
  });

  it('без dirtyPaths бейджей нет (обратная совместимость)', () => {
    render(<ChangedFilesList changes={changes} selectedPath={null} onSelect={() => {}} />);
    expect(screen.queryByTestId('dirty-badge')).toBeNull();
  });
});
