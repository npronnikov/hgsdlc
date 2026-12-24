import { expect, it } from 'vitest';
import { designReviewBridge } from './designReviewBridge';

it('previews typed feedback only inside the active frame and restores the original on removal', () => {
  const iframe = document.createElement('iframe');
  document.body.appendChild(iframe);
  try {
    const frame = iframe.contentWindow!;
    const element = frame.document.createElement('button');
    element.setAttribute('data-hgsdlc-anchor', 'id:send');
    element.setAttribute('data-hgsdlc-quote', 'Send');
    element.textContent = 'Send';
    element.style.padding = '4px';
    frame.document.body.appendChild(element);
    // Run only the trusted bridge in the test iframe, with no executable fixture markup.
    const host = frame as Window & typeof globalThis;
    host.Function(designReviewBridge('gate-channel', window.origin))();
    const show = (operations: unknown[], channel = 'gate-channel') => {
      const markers = operations.map((operation, i) => ({ id: String(i), selector: 'id:send',
        label: 'review', point: { x: 0.5, y: 0.5 }, operation }));
      frame.dispatchEvent(new MessageEvent('message', { source: frame.parent, origin: window.origin,
        data: { channel, type: 'markers', markers } }));
    };
    const changes = [
      { type: 'replace_text', old: 'Send', new: '<b>Apply</b>' },
      { type: 'set_style_value', property: 'padding', new: '12px' },
      { type: 'set_style_value', property: 'background-color', new: 'url(https://invalid.test/x)' },
    ];
    show(changes, 'another-file');
    expect(element.textContent).toBe('Send');
    show(changes);
    expect(element.textContent).toBe('<b>Apply</b>');
    expect(element.childElementCount).toBe(0);
    expect(element.style.padding).toBe('12px');
    expect(element.style.backgroundColor).toBe('');
    frame.dispatchEvent(new MessageEvent('message', { source: frame.parent, origin: window.origin,
      data: { channel: 'gate-channel', type: 'markers', markers: [],
        draft: { selector: 'id:send', operation: { type: 'replace_text', old: 'Send', new: 'Draft' } } } }));
    expect(element.textContent).toBe('Draft');
    expect(element.style.padding).toBe('4px');
    show([{ type: 'batch', changes: [
      { type: 'set_style_value', property: 'color', new: '#ffffff' },
      { type: 'set_style_value', property: 'background-color', new: '#000000' },
    ] }]);
    expect(element.style.color).toBe('rgb(255, 255, 255)');
    expect(element.style.backgroundColor).toBe('rgb(0, 0, 0)');
    show([]);
    expect(element.style.color).toBe('');
    expect(element.style.backgroundColor).toBe('');
    expect(element.textContent).toBe('Send');
    expect(element.style.padding).toBe('4px');
  } finally {
    iframe.remove();
  }
});
