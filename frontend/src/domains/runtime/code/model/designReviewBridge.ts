/** Only this script runs inside the opaque-origin HTML preview. */
export function designReviewBridge(channel: string, hostOrigin: string): string {
  return `(() => {
    'use strict';
    const channel = ${JSON.stringify(channel)};
    const hostOrigin = ${JSON.stringify(hostOrigin)};
    const anchorAttr = 'data-hgsdlc-anchor';
    let mode = 'preview';
    let markers = [];
    let hovered = null;
    let hoveredPoint = null;
    let selected = null;
    let selectedPoint = null;
    let pendingFrame = 0;
    let primary = '#10b981';
    let primaryHover = primary;
    let primaryText = '#fff';
    // Rebuild suggestions only in this frame. Keep the original anchor quotes for confirmation.
    const restore = new Map();
    function previewRequests(requests) {
      for (const [element, original] of restore) {
        if (original.text !== undefined) element.textContent = original.text;
        if (original.style === null) element.removeAttribute('style');
        else element.setAttribute('style', original.style);
      }
      restore.clear();
      for (const {selector, operation} of requests) {
        const changes = operation?.type === 'batch' && Array.isArray(operation.changes)
          ? operation.changes.slice(0, 6) : [operation];
        for (const item of changes) previewOne(selector, item);
      }
    }
    function previewOne(selector, operation) {
      const element = ids.get(selector);
      if (!element || !operation || typeof operation.new !== 'string' || operation.new.length > 512) return;
      if (!restore.has(element)) restore.set(element, {style:element.getAttribute('style')});
      const original = restore.get(element);
      if (operation.type === 'replace_text' && !element.childElementCount
          && element.getAttribute('data-hgsdlc-quote') === operation.old
          && !['script','style','template','noscript'].includes(element.localName)) {
        original.text ??= element.textContent;
        element.textContent = operation.new;
      } else if (['color','background-color','padding','margin','gap'].includes(operation.property)) {
        const color = operation.property === 'color' || operation.property === 'background-color';
        const literal = color ? /^#[0-9a-f]{6}$/i : /^(0|[1-9][0-9]{0,2})px$/;
        if (operation.type === 'set_style_token' && /^--[a-z_][a-z0-9_-]{0,125}$/i.test(operation.new)) {
          element.style.setProperty(operation.property, 'var(' + operation.new + ')', 'important');
        } else if (operation.type === 'set_style_value' && literal.test(operation.new)) {
          element.style.setProperty(operation.property, operation.new, 'important');
        }
      }
    }
    const originalTabs = new Map();
    const ids = new Map();
    for (const element of document.querySelectorAll('[' + anchorAttr + ']')) {
      const id = element.getAttribute(anchorAttr);
      if (id === 'ambiguous') continue;
      ids.set(id, ids.has(id) ? null : element);
    }
    const overlay = document.createElement('div');
    overlay.style.cssText = 'all:initial!important;position:fixed!important;inset:0!important;pointer-events:none!important;z-index:2147483647!important;';
    document.documentElement.appendChild(overlay);
    const layer = overlay.attachShadow({mode:'open'});
    const outlines = document.createElement('div');
    const dots = document.createElement('div');
    const addComment = document.createElement('button');
    addComment.type = 'button';
    addComment.textContent = '+';
    addComment.style.cssText = 'all:initial;position:fixed;pointer-events:auto;cursor:pointer;display:none;width:24px;height:24px;box-sizing:border-box;border-radius:4px;background:'+primary+';color:'+primaryText+';font:20px/24px sans-serif;text-align:center;box-shadow:0 1px 5px #0005;';
    addComment.addEventListener('pointerenter', () => { addComment.style.backgroundColor = primaryHover; });
    addComment.addEventListener('pointerleave', () => { addComment.style.backgroundColor = primary; });
    addComment.addEventListener('focus', () => { addComment.style.outline = '2px solid '+primary; });
    addComment.addEventListener('blur', () => { addComment.style.outline = ''; });
    addComment.addEventListener('click', event => {
      event.preventDefault(); event.stopPropagation();
      if (mode === 'comment' && hovered && hoveredPoint) select(hovered,event,hoveredPoint);
    });
    layer.append(outlines, dots, addComment);
    const dotButtons = new Map();
    const post = data => parent.postMessage({channel, ...data}, hostOrigin);
    let activeMarker = null;
    function showMarker(id, dot) {
      activeMarker = id;
      dot.style.backgroundColor = primaryHover;
      dot.style.boxShadow = '0 0 0 3px '+primary+', 0 2px 6px #0005';
      const rect = dot.getBoundingClientRect();
      post({type:'markerHover',id,point:{
        x:clamp((rect.left + rect.width / 2) / innerWidth),
        y:clamp((rect.top + rect.height / 2) / innerHeight)
      }});
    }
    function hideMarker(id, dot) {
      dot.style.backgroundColor = primary;
      dot.style.boxShadow = '0 1px 5px #0005';
      if (activeMarker !== id) return;
      activeMarker = null;
      post({type:'markerLeave',id});
    }
    const targetOf = event => {
      const element = event.target instanceof Element && event.target.closest('[' + anchorAttr + ']');
      return element || null;
    };
    const clamp = value => Math.max(0, Math.min(1, value));
    const pointFor = (element, event) => {
      const rect = element.getBoundingClientRect();
      if (!rect.width || !rect.height) return null;
      return event instanceof MouseEvent ? { x: clamp((event.clientX - rect.left) / rect.width), y: clamp((event.clientY - rect.top) / rect.height) } : { x: 0.5, y: 0.5 };
    };
    const viewport = () => ({width: window.innerWidth, height: window.innerHeight});
    function select(element, event, point = pointFor(element, event)) {
      if (!point) return;
      selected = element; selectedPoint = point;
      const id = element.getAttribute(anchorAttr);
      if (id === 'ambiguous' || ids.get(id) !== element) { post({type:'selectionError'}); return; }
      post({type:'selected', selector:id, point, viewport:viewport(), quote:element.getAttribute('data-hgsdlc-quote') || '', elementTag:element.localName,
        simpleText:element.childElementCount === 0 && !!element.textContent.trim() && element.textContent.length <= 512});
      scheduleDraw();
    }
    function box(element, color, kind) {
      if (!element) return;
      const rect = element.getBoundingClientRect();
      if (!rect.width || !rect.height) return;
      const outline = document.createElement('div');
      outline.dataset.hgsdlcOutline = kind;
      outline.style.cssText = 'all:initial;position:fixed;pointer-events:none;box-sizing:border-box;border:1.5px solid '+color+';border-radius:3px;box-shadow:0 0 0 1px rgba(255,255,255,.75);';
      Object.assign(outline.style,{left:rect.left+'px',top:rect.top+'px',width:rect.width+'px',height:rect.height+'px'});
      outlines.appendChild(outline);
    }
    function draw() {
      pendingFrame = 0;
      outlines.replaceChildren();
      addComment.style.display = 'none';
      if (mode === 'edit' && selected) {
        const rect = selected.getBoundingClientRect();
        post({type:'editBounds', selector:selected.getAttribute(anchorAttr),
          left:rect.left, right:rect.right, top:rect.top, bottom:rect.bottom});
      }
      if (mode === 'edit' && hovered) box(hovered, primary, 'hover');
      if (mode === 'comment' && hovered) {
        box(hovered, primary, 'hover');
        const rect = hovered.getBoundingClientRect();
        if (rect.width && rect.height && rect.right > 0 && rect.bottom > 0 && rect.left < innerWidth && rect.top < innerHeight) {
          addComment.style.left = Math.max(0, Math.min(innerWidth - 24, rect.right - 24)) + 'px';
          addComment.style.top = Math.max(0, Math.min(innerHeight - 24, rect.top)) + 'px';
          addComment.style.display = 'block';
        }
      }
      if (selected !== hovered || mode === 'edit') box(selected, primary, 'selected');
      if (mode !== 'edit' && selected && selectedPoint) {
        const rect = selected.getBoundingClientRect();
        const pin = document.createElement('span');
        pin.style.cssText = 'position:fixed;pointer-events:none;width:12px;height:12px;box-sizing:border-box;border:2px solid '+primary+';background:white;border-radius:50%;transform:translate(-50%,-50%);';
        pin.style.left = rect.left + rect.width * selectedPoint.x + 'px';
        pin.style.top = rect.top + rect.height * selectedPoint.y + 'px';
        outlines.appendChild(pin);
      }
      const currentMarkers = new Set();
      for (const marker of markers) {
        const element = ids.get(marker.selector);
        if (!element) continue;
        const rect = element.getBoundingClientRect();
        if (!rect.width || !rect.height) continue;
        const x = rect.left + rect.width * marker.point.x;
        const y = rect.top + rect.height * marker.point.y;
        if (x < 0 || y < 0 || x > innerWidth || y > innerHeight) continue;
        currentMarkers.add(marker.id);
        let button = dotButtons.get(marker.id);
        if (!button) {
          button = document.createElement('span');
          button.setAttribute('role','img');
          button.tabIndex = 0;
          button.dataset.hgsdlcMarker = marker.id;
          button.style.cssText = 'all:initial;position:fixed;pointer-events:auto;display:block;width:18px;height:18px;box-sizing:border-box;border:2px solid white;box-shadow:0 1px 5px #0005;border-radius:50%;transform:translate(-50%,-50%);transition:box-shadow 120ms,background-color 120ms;';
          button.addEventListener('pointerenter', () => showMarker(marker.id, button));
          button.addEventListener('pointerleave', () => hideMarker(marker.id, button));
          button.addEventListener('focus', () => showMarker(marker.id, button));
          button.addEventListener('blur', () => hideMarker(marker.id, button));
          dotButtons.set(marker.id, button);
          dots.appendChild(button);
        }
        button.setAttribute('aria-label',marker.label);
        button.style.backgroundColor = marker.operation ? primaryHover : primary;
        button.textContent = marker.operation ? '✎' : '';
        button.style.textAlign = 'center';
        button.style.color = primaryText;
        button.style.font = '12px/14px sans-serif';
        button.style.left = x+'px'; button.style.top = y+'px';
        if (activeMarker === marker.id) showMarker(marker.id, button);
      }
      for (const [id,button] of dotButtons) {
        if (!currentMarkers.has(id)) {
          hideMarker(id, button);
          button.remove(); dotButtons.delete(id);
        }
      }
    }
    function scheduleDraw() {
      if (!pendingFrame) pendingFrame = requestAnimationFrame(draw);
    }
    function changeMode(value) {
      if (mode === value) return;
      mode = value; selected = null; selectedPoint = null; hovered = null; hoveredPoint = null;
      if (mode === 'preview') {
        for (const [element, previous] of originalTabs) {
          if (previous === null) element.removeAttribute('tabindex'); else element.setAttribute('tabindex',previous);
        }
        originalTabs.clear();
      } else if (originalTabs.size === 0) {
        for (const element of ids.values()) {
          if (!element) continue;
          originalTabs.set(element,element.getAttribute('tabindex'));
          element.setAttribute('tabindex','0');
        }
      }
      scheduleDraw();
    }
    const validPoint = point => point && Number.isFinite(point.x) && Number.isFinite(point.y) && point.x >= 0 && point.x <= 1 && point.y >= 0 && point.y <= 1;
    window.addEventListener('message', event => {
      if (event.source !== parent || event.origin !== hostOrigin || !event.data || event.data.channel !== channel) return;
      const data = event.data;
      if (data.type === 'mode' && ['preview','comment','edit'].includes(data.mode)) {
        if (typeof data.addCommentLabel === 'string') {
          addComment.setAttribute('aria-label', data.addCommentLabel);
          addComment.title = data.addCommentLabel;
        }
        if (typeof data.primary === 'string' && typeof data.primaryHover === 'string' && typeof data.primaryText === 'string') {
          primary = data.primary; primaryHover = data.primaryHover; primaryText = data.primaryText;
          addComment.style.backgroundColor = primary;
          addComment.style.color = primaryText;
          scheduleDraw();
        }
        changeMode(data.mode);
      }
      if (data.type === 'markers' && Array.isArray(data.markers) && data.markers.length <= 512) {
        markers = data.markers.filter(marker => marker && typeof marker.id === 'string' && typeof marker.selector === 'string' && typeof marker.label === 'string' && validPoint(marker.point));
        if (mode === 'edit' && data.editing === false) { selected = null; selectedPoint = null; }
        previewRequests(data.draft && typeof data.draft.selector === 'string' ? [...markers, data.draft] : markers);
        scheduleDraw();
      }
      if (data.type === 'focus' && typeof data.selector === 'string') {
        const element = ids.get(data.selector);
        if (element) { selected = element; selectedPoint = validPoint(data.point) ? data.point : null; element.scrollIntoView({block:'center',inline:'nearest'}); scheduleDraw(); }
      }
    });
    document.addEventListener('pointermove', event => {
      if (mode === 'preview' || event.composedPath().includes(overlay)) return;
      const target = targetOf(event);
      hoveredPoint = target ? pointFor(target,event) : null;
      if (target !== hovered) { hovered = target; scheduleDraw(); }
    },true);
    document.documentElement.addEventListener('pointerleave', () => { hovered = null; hoveredPoint = null; scheduleDraw(); });
    document.addEventListener('click', event => {
      if (event.composedPath().includes(overlay)) return;
      if (mode !== 'preview') {
        event.preventDefault(); event.stopPropagation();
        const target = targetOf(event); if (target) select(target,event);
        return;
      }
      const link = event.target instanceof Element && event.target.closest('a[href="about:srcdoc#"]');
      if (!link) return;
      event.preventDefault();
      const target = link.getAttribute('data-hgsdlc-nav');
      if (target) post({type:'navigate',artifactVersionId:target});
    },true);
    document.addEventListener('keydown', event => {
      if (mode === 'edit' && event.key === 'Escape') { post({type:'cancelEdit'}); return; }
      if (mode === 'preview' || event.composedPath().includes(overlay) || (event.key !== 'Enter' && event.key !== ' ')) return;
      const target = targetOf(event);
      if (!target) return;
      event.preventDefault(); event.stopPropagation(); select(target,event);
    },true);
    document.addEventListener('submit', event => event.preventDefault(), true);
    window.addEventListener('resize',scheduleDraw);
    document.addEventListener('scroll',scheduleDraw,true);
    if (typeof ResizeObserver !== 'undefined') new ResizeObserver(scheduleDraw).observe(document.documentElement);
    post({type:'ready'});
  })();`;
}
