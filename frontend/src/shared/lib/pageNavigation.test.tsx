import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { HashRouter, Link, MemoryRouter, useLocation } from 'react-router-dom';
import { Dropdown } from 'antd';
import { usePageNavigation, followMenuLinkOnEnter } from './pageNavigation';
import { RouterButton } from '../ui/RouterButton';

function Surface() {
  const navigation = usePageNavigation();
  const location = useLocation();
  return <><output>{location.pathname + location.search}</output>
    <div data-testid="surface" {...navigation('/target?runId=r%201')}>
      <span>Background</span><a href="#nested"><span>Nested link</span></a>
      <button>Action</button><input aria-label="Input" />
      <span contentEditable suppressContentEditableWarning>Editable</span>
      <Dropdown menu={{ items: [{ key: 'navigate', label: <Link to="/menu-target">Menu destination</Link>, onClick: followMenuLinkOnEnter }, { key: 'action', label: 'Menu action' }] }} trigger={['click']}>
        <span role="button" tabIndex={0}>Menu</span>
      </Dropdown>
    </div>
    <RouterButton to="/create?flowId=f%401" icon={<span>+</span>}>Create</RouterButton>
    <RouterButton to="/blocked" disabled>Blocked</RouterButton>
  </>;
}
afterEach(() => { cleanup(); vi.restoreAllMocks(); window.history.replaceState(null, '', '/'); });
function mount() { render(<MemoryRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }} initialEntries={['/source?filter=x']}><Surface /></MemoryRouter>); }
function aux(element: HTMLElement, button = 1) { fireEvent(element, new MouseEvent('auxclick', { bubbles: true, cancelable: true, button })); }

describe('page navigation', () => {
  it('keeps ordinary navigation in the current tab', () => {
    const open = vi.spyOn(window, 'open').mockReturnValue(null); mount();
    fireEvent.click(screen.getByText('Background'));
    expect(screen.getByRole('status').textContent).toBe('/target?runId=r%201');
    expect(open).not.toHaveBeenCalled();
  });
  it.each([{ ctrlKey: true }, { metaKey: true }])('opens a modifier click once without changing source %j', (modifiers) => {
    const open = vi.spyOn(window, 'open').mockReturnValue(null); mount();
    fireEvent.click(screen.getByText('Background'), modifiers);
    expect(open).toHaveBeenCalledTimes(1);
    expect(open).toHaveBeenCalledWith('/target?runId=r%201', '_blank', 'noopener');
    expect(screen.getByRole('status').textContent).toBe('/source?filter=x');
  });
  it('handles middle click but ignores right click', () => {
    const open = vi.spyOn(window, 'open').mockReturnValue(null); mount();
    aux(screen.getByText('Background')); aux(screen.getByText('Background'), 2);
    fireEvent.click(screen.getByText('Background'), { button: 2 });
    expect(open).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('status').textContent).toBe('/source?filter=x');
  });
  it.each(['Nested link', 'Action', 'Editable', 'Menu'])('leaves nested control %s to its owner', (text) => {
    const open = vi.spyOn(window, 'open').mockReturnValue(null); mount();
    fireEvent.click(screen.getByText(text), { ctrlKey: true }); aux(screen.getByText(text));
    expect(open).not.toHaveBeenCalled();
    expect(screen.getByRole('status').textContent).toBe('/source?filter=x');
  });
  it('leaves inputs and prevented events alone', () => {
    const open = vi.spyOn(window, 'open').mockReturnValue(null); mount();
    fireEvent.click(screen.getByLabelText('Input'), { ctrlKey: true });
    const target = screen.getByText('Background');
    target.addEventListener('click', (e) => e.preventDefault());
    fireEvent.click(target, { ctrlKey: true });
    expect(open).not.toHaveBeenCalled();
  });
  it('uses HashRouter addresses under the current deployment prefix', () => {
    window.history.replaceState(null, '', '/ui/path/?deployment=1#/source');
    const open = vi.spyOn(window, 'open').mockReturnValue(null);
    render(<HashRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}><Surface /></HashRouter>);
    fireEvent.click(screen.getByText('Background'), { ctrlKey: true });
    const href = open.mock.calls[0]![0] as string;
    expect(new URL(href, window.location.href).pathname + new URL(href, window.location.href).search + new URL(href, window.location.href).hash).toBe('/ui/path/?deployment=1#/target?runId=r%201');
    expect(screen.getByRole('link', { name: '+ Create' })).toHaveAttribute('href', '#/create?flowId=f%401');
  });
  it('provides an accessible anchor button with normal keyboard navigation', async () => {
    mount(); const link = screen.getByRole('link', { name: '+ Create' });
    expect(link.tagName).toBe('A'); expect(link.querySelector('button')).toBeNull();
    expect(link).toHaveAttribute('href', '/create?flowId=f%401');
    link.focus(); await userEvent.keyboard('{Enter}');
    expect(screen.getByRole('status').textContent).toBe('/create?flowId=f%401');
  });
  it('preserves native modifier events on button links and disables blocked links', () => {
    mount(); const link = screen.getByRole('link', { name: '+ Create' });
    const event = new MouseEvent('click', { bubbles: true, cancelable: true, ctrlKey: true });
    let nativeDefault = false;
    const stopBrowser = (e: Event) => { nativeDefault = !e.defaultPrevented; e.preventDefault(); };
    document.addEventListener('click', stopBrowser, { once: true });
    link.dispatchEvent(event); expect(nativeDefault).toBe(true);
    expect(screen.getByRole('status').textContent).toBe('/source?filter=x');
    expect(screen.queryByRole('link', { name: 'Blocked' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Blocked' })).toBeDisabled();
  });
});

it('does not navigate the card for middle clicks originating in an AntD portal menu', async () => {
  const open = vi.spyOn(window, 'open').mockReturnValue(null);
  mount();
  fireEvent.click(screen.getByText('Menu'));
  const action = await screen.findByText('Menu action');
  expect(screen.getByTestId('surface').contains(action)).toBe(false);
  aux(action);
  expect(open).not.toHaveBeenCalled();
  expect(screen.getByRole('status').textContent).toBe('/source?filter=x');
});

it('activates a focused AntD menuitem with Enter without requiring focus on its nested anchor', async () => {
  mount();
  fireEvent.click(screen.getByText('Menu'));
  fireEvent.keyDown(window, { key: 'Tab', keyCode: 9, which: 9 });
  expect(document.activeElement).toBe(await screen.findByRole('menuitem', { name: 'Menu destination' }));
  fireEvent.keyDown(document.activeElement!, { key: 'Enter', keyCode: 13, which: 13 });
  expect(screen.getByRole('status').textContent).toBe('/menu-target');
});

it('keeps Enter navigation working when AntD focuses the nested menu anchor', async () => {
  mount();
  fireEvent.click(screen.getByText('Menu'));
  const link = await screen.findByRole('link', { name: 'Menu destination' });
  link.focus();
  await userEvent.keyboard('{Enter}');
  expect(screen.getByRole('status').textContent).toBe('/menu-target');
});
