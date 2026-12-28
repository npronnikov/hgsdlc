import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { Alert, Button, Dropdown, Popover, Slider, Space, Spin, theme } from 'antd';
import { EditOutlined, EyeOutlined, CommentOutlined, DesktopOutlined, MinusOutlined, MobileOutlined, PlusOutlined, TabletOutlined, ZoomInOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { sha256 } from 'js-sha256';
import { v4 as uuidv4 } from 'uuid';
import { isolatedWorkspaceDocument } from '../model/designReviewMarkup';
import { styleProperties, type StyleTokens, selectorKey, visualTargetMatches, type DesignReviewPoint, type VisualReviewAnchor } from '../model/designReview';
import type { DataSourceAdapter, FileRevisionContext } from '../model/types';
import type { DesignReviewInteraction } from './designReviewInteraction';

const VIEWPORTS = {
  desktop: { width: 1440, height: 900 },
  tablet: { width: 768, height: 1024 },
  mobile: { width: 390, height: 844 },
} as const;

type Viewport = keyof typeof VIEWPORTS;
const VIEWPORT_ICONS = { desktop: DesktopOutlined, tablet: TabletOutlined, mobile: MobileOutlined };
const CANVAS_PADDING = 16;
const MARKER_CARD_CLOSE_DELAY = 300;
type Mode = 'preview' | 'comment' | 'edit';
interface RenderedPage {
  styleTokens?: StyleTokens;
  path: string; content: string; channel: string; srcDoc?: string; imageUrl?: string; hash: string; sourceKey?: string; revisionKey: string; navigationKey: string; navigation: readonly string[] }
interface MarkerCard {
  channel: string;
  ids: readonly string[];
  left: number;
  top?: number;
  bottom?: number;
  width: number;
  maxHeight: number;
}

interface WorkspacePreview {
  path: string;
  content: string;
  format?: 'svg';
  revision?: FileRevisionContext;
  repositoryAlias?: string | null;
  workingTree?: boolean;
  navigationPaths: readonly string[];
  dataSource: DataSourceAdapter;
  onSelectPath?: (path: string) => void;
  interaction?: DesignReviewInteraction;
}

async function loadWorkspaceResource(dataSource: DataSourceAdapter, path: string, mediaType: string,
  revision?: FileRevisionContext, workingTree?: boolean, registeredPaths?: ReadonlySet<string>): Promise<Uint8Array | undefined> {
  try {
    let file;
    if (revision?.contextType === 'RUN_ARTIFACT') {
      if (!registeredPaths?.has(path)) return undefined;
    } else if (revision && workingTree === false) {
      // The gate file model is a Git revision, and the run raw endpoint serves the current checkout.
      if (mediaType !== 'text/css' && mediaType !== 'application/json') return undefined;
      file = await dataSource.loadFile(path);
      if (file.repository_alias !== revision.repositoryAlias || file.base_sha !== revision.baseSha
        || file.head_sha !== revision.headSha || file.is_working_tree !== false || file.deleted || file.too_large || file.is_binary) return undefined;
      return new TextEncoder().encode(file.content ?? '');
    }
    if (mediaType === 'application/json') {
      file = await dataSource.loadFile(path);
      if (file.deleted || file.too_large || file.is_binary) return undefined;
      return new TextEncoder().encode(file.content ?? '');
    }
    const blob = await dataSource.loadRaw?.(path);
    if (blob) {
      if (blob.size > 1_000_000) throw new Error('Visual preview exceeds the render budget');
      return new Uint8Array(await blob.arrayBuffer());
    }
    if (mediaType !== 'text/css') return undefined;
    file ??= await dataSource.loadFile(path);
    if (file.deleted || file.too_large || file.is_binary) return undefined;
    return new TextEncoder().encode(file.content ?? '');
  } catch (reason) {
    // Authorization or missing resource must never fall back to a different source.
    if ([403, 404].includes((reason as { status?: number }).status ?? 0)) return undefined;
    throw reason;
  }
}
function pointOf(value: unknown): DesignReviewPoint | null {
  if (typeof value !== 'object' || value === null || !('x' in value) || !('y' in value)) return null;
  const { x, y } = value;
  return typeof x === 'number' && typeof y === 'number' && Number.isFinite(x) && Number.isFinite(y)
    && x >= 0 && x <= 1 && y >= 0 && y <= 1 ? { x, y } : null;
}

function selectorOf(value: unknown): Pick<VisualReviewAnchor, 'element_id' | 'element_path'> | undefined {
  if (typeof value !== 'string') return undefined;
  if (/^id:[A-Za-z0-9_.:-]{1,128}$/.test(value)) return { element_id: value.slice(3) };
  if (/^path:(?:0|[1-9][0-9]{0,5})(?:\.(?:0|[1-9][0-9]{0,5})){0,31}$/.test(value)) return { element_path: value.slice(5) };
  return undefined;
}

export default function DesignReviewWorkbench({ workspace }: { workspace: WorkspacePreview }): JSX.Element {
  const { path, content, format, revision, repositoryAlias, workingTree, navigationPaths, dataSource, interaction } = workspace;
  const { t } = useTranslation();
  const { token } = theme.useToken();
  const revisionKey = JSON.stringify([revision, workingTree]);
  const navigationKey = JSON.stringify([...new Set(navigationPaths)].sort());
  const currentRevision = useRef(revision);
  currentRevision.current = revision;
  const [viewport, setViewport] = useState<Viewport>('desktop');
  const [zoom, setZoom] = useState<number | null>(null);
  const inspector = useRef<HTMLDivElement>(null);
  const editBounds = useRef<{ channel: string; selector: string; left: number; top: number; right: number; bottom: number }>();
  const [mode, setMode] = useState<Mode>('preview');
  const [page, setPage] = useState<RenderedPage | null>(null);
  const [error, setError] = useState('');
  const [selectionError, setSelectionError] = useState(false);
  const [availableWidth, setAvailableWidth] = useState(1440);
  const [markerCard, setMarkerCard] = useState<MarkerCard | null>(null);
  const markerCardElement = useRef<HTMLDivElement>(null);
  const markerCardHovered = useRef(false);
  const markerCardCloseTimer = useRef<number | undefined>(undefined);
  const workbench = useRef<HTMLDivElement>(null);
  const canvas = useRef<HTMLDivElement>(null);
  const frame = useRef<HTMLIFrameElement>(null);
  const logical = VIEWPORTS[viewport];
  const scale = zoom ?? Math.min(1, Math.max(1, availableWidth - 2 * CANVAS_PADDING) / logical.width);
  const zoomPercent = Math.round(scale * 100);
  const adjustZoom = (delta: number) => setZoom(Math.max(10, Math.min(200, zoomPercent + delta)) / 100);
  const DeviceIcon = VIEWPORT_ICONS[viewport];
  const currentPage = page?.path === path && page.content === content && page.sourceKey === dataSource.sourceKey
    && page.revisionKey === revisionKey && page.navigationKey === navigationKey ? page : null;
  const canComment = !!revision && Boolean(interaction?.canComment) && (format !== 'svg' || !!currentPage?.hash);
  const canEdit = canComment && format !== 'svg' && !!interaction?.previewChanges;
  const editor = interaction?.editor;
  const editing = editor && currentPage && visualTargetMatches(editor.target, revision, currentPage.hash) ? editor : undefined;
  const effectiveMode = mode === 'edit' && canEdit ? 'edit' : mode === 'comment' && canComment ? 'comment' : 'preview';
  const switchMode = (next: Mode) => {
    if (editor?.locked) return;
    if (next !== 'edit') editor?.cancel();
    setSelectionError(false);
    setMode(next);
  };
  const matchingMarkers = interaction?.markers.filter(marker => currentPage && visualTargetMatches(marker.target, revision, currentPage.hash)) ?? [];
  const markers = matchingMarkers
    .map(marker => ({ id: marker.id, selector: selectorKey(marker.target.visualContext), point: marker.target.visualContext.point, label: marker.label,
      operation: interaction?.previewChanges && !marker.target.visualContext.artifact_version_id
        ? marker.target.visualContext.operation : undefined }));
  const cardMarkers = markerCard && markerCard.channel === currentPage?.channel
    ? matchingMarkers.filter(marker => markerCard.ids.includes(marker.id)) : [];
  const focus = interaction?.focus;
  const focusOnFile = focus && revision && focus.target.revision.sourceKey === revision.sourceKey
    && (revision.contextType === 'RUN_ARTIFACT' ? focus.target.revision.contextType === 'RUN_ARTIFACT'
      && revision.artifactContext.workspace_path === focus.target.revision.artifactContext.workspace_path
      : focus.target.revision.contextType !== 'RUN_ARTIFACT' && focus.target.revision.repositoryAlias === revision.repositoryAlias
      && focus.target.revision.filePath === revision.filePath);
  const verifiedFocus = focusOnFile && currentPage && visualTargetMatches(focus.target, revision, currentPage.hash) ? focus : undefined;
  const sentFocus = useRef<{ channel: string; requestId: string } | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    let imageUrl: string | undefined;
    setError(''); setSelectionError(false); setPage(null);
    async function render() {
      const channel = uuidv4();
      const sourceRevision = currentRevision.current;
      const registeredPaths = sourceRevision?.contextType === 'RUN_ARTIFACT'
        ? new Set(await dataSource.loadRegisteredArtifactPaths?.(sourceRevision.artifactContext) ?? []) : undefined;
      if (format === 'svg') {
        const historical = sourceRevision && sourceRevision.contextType !== 'RUN_ARTIFACT' && workingTree === false;
        if (!dataSource.loadRaw && !content) throw new Error(t('code.previewNoLoadRaw'));
        const blob = historical || !dataSource.loadRaw
          ? new Blob([content], { type: 'image/svg+xml' }) : await dataSource.loadRaw(path);
        if (controller.signal.aborted) return;
        let hash = '';
        if (sourceRevision && blob.size <= 512_000) {
          const bytes = new Uint8Array(await blob.arrayBuffer());
          const text = new TextDecoder('utf-8', { ignoreBOM: true }).decode(bytes);
          const matchesSource = sourceRevision.contextType === 'RUN_ARTIFACT'
            ? registeredPaths?.has(path) && sha256(text.replace(/^\uFEFF/, '').replace(/\r\n|\r/g, '\n')) === sourceRevision.artifactContext.content_sha256
            : text === content;
          if (matchesSource) hash = sha256(bytes);
        }
        if (controller.signal.aborted) return;
        // The SVG stays in the browser's image context; its markup is never mounted into the host DOM.
        imageUrl = URL.createObjectURL(blob.type === 'image/svg+xml' ? blob : new Blob([blob], { type: 'image/svg+xml' }));
        setPage({ path, content, channel, imageUrl, hash, sourceKey: dataSource.sourceKey, revisionKey, navigationKey, navigation: [] });
        return;
      }
      if (path.startsWith('.hgsdlc/') && !registeredPaths?.has(path)) throw new Error(t('designReview.anchorUnavailable'));
      let bytes = new TextEncoder().encode(content);
      if (sourceRevision && dataSource.loadRaw && (sourceRevision.contextType === 'RUN_ARTIFACT' || workingTree !== false)) {
        const blob = await dataSource.loadRaw(path);
        if (blob.size > 512_000) throw new Error('Visual preview exceeds the render budget');
        const raw = new Uint8Array(await blob.arrayBuffer());
        const rawText = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(raw);
        if (sourceRevision.contextType === 'RUN_ARTIFACT') {
          const normalized = rawText.replace(/^\uFEFF/, '').replace(/\r\n|\r/g, '\n');
          if (sha256(normalized) !== sourceRevision.artifactContext.content_sha256) throw new Error(t('designReview.anchorUnavailable'));
        } else if (rawText !== content) {
          throw new Error(t('designReview.anchorUnavailable'));
        }
        bytes = raw;
      }
      const rawContent = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
      const hash = sha256(bytes);
      const targets: string[] = JSON.parse(navigationKey);
      const allowedNavigation = registeredPaths ? targets.filter(target => registeredPaths.has(target)) : targets;
      const manifests = new Set<string>();
      const srcDoc = await isolatedWorkspaceDocument(path, rawContent, repositoryAlias, allowedNavigation,
        (target, mediaType) => {
          if (mediaType === 'text/css' && /(?:^|\/)tokens\.css$/i.test(target)) {
            manifests.add(target.replace(/tokens\.css$/i, 'manifest.json'));
          }
          return loadWorkspaceResource(dataSource, target, mediaType, sourceRevision, workingTree, registeredPaths);
        }, channel, window.location.origin, controller.signal);
      let styleTokens: StyleTokens | undefined;
      for (const manifest of [...manifests].slice(0, 4)) {
        if (controller.signal.aborted) return;
        try {
          const manifestBytes = await loadWorkspaceResource(dataSource, manifest, 'application/json', sourceRevision, workingTree, registeredPaths);
          if (!manifestBytes || manifestBytes.length > 128_000) continue;
          const tokens = JSON.parse(new TextDecoder().decode(manifestBytes))?.style_tokens;
          if (!tokens || typeof tokens !== 'object' || Array.isArray(tokens)) continue;
          styleTokens = {};
          for (const property of styleProperties) {
            const names = tokens[property];
            if (Array.isArray(names)) styleTokens[property] = names.slice(0, 128).filter(name =>
              typeof name === 'string' && /^--[a-z_][a-z0-9_-]{0,125}$/i.test(name));
          }
          break;
        } catch {
          // A missing or unreadable palette must not prevent ordinary review.
        }
      }
      if (!controller.signal.aborted) setPage({ path, content, channel, srcDoc, styleTokens, hash, sourceKey: dataSource.sourceKey, revisionKey, navigationKey, navigation: allowedNavigation });
    }
    void render().catch((reason: unknown) => {
      if (!controller.signal.aborted) setError(reason instanceof Error ? reason.message : String(reason));
    });
    return () => { controller.abort(); if (imageUrl) URL.revokeObjectURL(imageUrl); };
  }, [path, content, format, repositoryAlias, navigationKey, dataSource, revisionKey, workingTree, t]);

  useEffect(() => {
    const node = canvas.current;
    if (!node) return;
    const update = () => { if (node.clientWidth > 0) setAvailableWidth(node.clientWidth); };
    update();
    if (typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver(update);
    observer.observe(node);
    return () => observer.disconnect();
  }, [currentPage?.channel]);

  useEffect(() => {
    if (!verifiedFocus) return;
    const { width, height } = verifiedFocus.target.visualContext.viewport;
    const match = (Object.keys(VIEWPORTS) as Viewport[]).find(key => VIEWPORTS[key].width === width && VIEWPORTS[key].height === height);
    if (match) setViewport(match);
  }, [verifiedFocus]);

  const previousZoom = useRef(zoom);
  useLayoutEffect(() => {
    const fitRequested = previousZoom.current !== null && zoom === null;
    previousZoom.current = zoom;
    if (!canvas.current || !currentPage?.channel || (zoom === null && !fitRequested && !(format === 'svg' && verifiedFocus))) return;
    const node = canvas.current;
    node.scrollLeft = Math.max(0, node.scrollWidth - node.clientWidth) / 2;
    node.scrollTop = Math.max(0, node.scrollHeight - node.clientHeight) / 2;
  }, [currentPage?.channel, format, verifiedFocus, viewport, scale, zoom]);

  // The frame reports logical pixels. Its own bounding box already includes the current zoom.
  const editingTarget = editing?.target;
  const placeInspector = useCallback(() => {
    const card = inspector.current;
    const rect = frame.current?.getBoundingClientRect();
    const area = canvas.current?.getBoundingClientRect();
    const root = workbench.current?.getBoundingClientRect();
    if (!card || !rect || !area || !root) return;
    const gap = 12;
    const width = card.offsetWidth;
    const height = card.offsetHeight;
    let left = (area.width - width) / 2;
    let top = area.height - height - gap;
    const box = editBounds.current;
    if (box && box.channel === currentPage?.channel && editingTarget && box.selector === selectorKey(editingTarget.visualContext)) {
      const x = rect.left - area.left + box.left * rect.width / logical.width;
      const right = rect.left - area.left + box.right * rect.width / logical.width;
      const y = rect.top - area.top + box.top * rect.height / logical.height;
      const bottom = rect.top - area.top + box.bottom * rect.height / logical.height;
      if (area.width >= 520 && right >= 0 && x < area.width && bottom >= 0 && y < area.height) {
        if (right + width + 2 * gap <= area.width || x >= width + 2 * gap) {
          left = right + width + 2 * gap <= area.width ? right + gap : x - width - gap;
          top = y;
        } else {
          left = (x + right - width) / 2;
          if (bottom + height + 2 * gap <= area.height) top = bottom + gap;
          else if (y >= height + 2 * gap) top = y - height - gap;
        }
      }
    }
    card.style.left = area.left - root.left + Math.max(gap, Math.min(left, area.width - width - gap)) + 'px';
    card.style.top = area.top - root.top + Math.max(gap, Math.min(top, area.height - height - gap)) + 'px';
  }, [currentPage?.channel, editingTarget, logical.width, logical.height]);

  useLayoutEffect(() => {
    const node = canvas.current;
    const panel = inspector.current;
    if (!node || !panel) return;
    placeInspector();
    const observer = typeof ResizeObserver === 'undefined' ? undefined : new ResizeObserver(placeInspector);
    observer?.observe(node);
    observer?.observe(panel);
    return () => observer?.disconnect();
  }, [placeInspector, scale, effectiveMode]);

  useEffect(() => {
    if (!editing || editing.locked) return;
    const dismiss = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !event.defaultPrevented) editing.cancel();
    };
    window.addEventListener('keydown', dismiss);
    return () => window.removeEventListener('keydown', dismiss);
  }, [editing]);

  const lastEditor = useRef(editor);
  useLayoutEffect(() => { lastEditor.current = editor; });
  useEffect(() => () => { lastEditor.current?.cancel(); }, []);
  useEffect(() => {
    if (editor && !editor.locked && ((currentPage && !editing) || error)) editor.cancel();
  }, [editor, editing, currentPage, error]);

  function sendState(forceFocus = false) {
    if (!currentPage || !frame.current?.contentWindow) return;
    const target = frame.current.contentWindow;
    const channel = currentPage.channel;
    const styles = getComputedStyle(document.documentElement);
    target.postMessage({ channel, type: 'mode', mode: effectiveMode, addCommentLabel: t('designReview.addComment'),
      primary: styles.getPropertyValue('--primary').trim() || token.colorPrimary,
      primaryHover: styles.getPropertyValue('--primary-hover').trim() || token.colorPrimaryHover,
      primaryText: styles.getPropertyValue('--btn-primary-text').trim() || token.colorTextLightSolid }, '*');
    const draft = effectiveMode === 'edit' && editing?.preview
      ? { selector: selectorKey(editing.target.visualContext), operation: editing.preview } : undefined;
    target.postMessage({ channel, type: 'markers', markers, editing: !!editing, ...(draft ? { draft } : {}) }, '*');
    if (verifiedFocus && (forceFocus || sentFocus.current?.channel !== channel || sentFocus.current.requestId !== verifiedFocus.requestId)) {
      target.postMessage({ channel, type: 'focus', selector: selectorKey(verifiedFocus.target.visualContext),
        point: verifiedFocus.target.visualContext.point }, '*');
      sentFocus.current = { channel, requestId: verifiedFocus.requestId };
    }
  }
  const latestState = useRef(sendState);
  latestState.current = sendState;
  useEffect(() => { latestState.current(); }, [currentPage, effectiveMode, interaction?.markers, interaction?.previewChanges, editing?.preview, editing?.target, verifiedFocus, viewport, t,
    token.colorPrimary, token.colorPrimaryHover, token.colorTextLightSolid]);
  useEffect(() => {
    const observer = new MutationObserver(() => latestState.current());
    observer.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
    return () => observer.disconnect();
  }, []);

  const cancelMarkerCardClose = useCallback(() => {
    window.clearTimeout(markerCardCloseTimer.current);
    markerCardCloseTimer.current = undefined;
  }, []);

  const closeMarkerCard = useCallback(() => {
    cancelMarkerCardClose();
    markerCardHovered.current = false;
    setMarkerCard(null);
  }, [cancelMarkerCardClose]);

  function scheduleMarkerCardClose(id?: string) {
    cancelMarkerCardClose();
    markerCardCloseTimer.current = window.setTimeout(() => {
      markerCardCloseTimer.current = undefined;
      const card = markerCardElement.current;
      if (card && (markerCardHovered.current || card.contains(document.activeElement))) return;
      setMarkerCard(current => !id || current?.ids.includes(id) ? null : current);
    }, MARKER_CARD_CLOSE_DELAY);
  }

  function showMarkerCard(ids: readonly string[], x: number, y: number) {
    if (!currentPage || !workbench.current || !canvas.current) return;
    cancelMarkerCardClose();
    if (!markerCardElement.current) markerCardHovered.current = false;
    const root = workbench.current.getBoundingClientRect();
    const bounds = canvas.current.getBoundingClientRect();
    const gap = 14;
    const margin = 8;
    const width = Math.min(320, Math.max(0, bounds.width - 2 * margin));
    const preferredLeft = x + gap + width <= bounds.right - margin ? x + gap : x - gap - width;
    const left = Math.max(bounds.left + margin, Math.min(preferredLeft, bounds.right - width - margin)) - root.left;
    const opensBelow = y <= bounds.top + bounds.height / 2;
    setMarkerCard({ channel: currentPage.channel, ids, left, width,
      ...(opensBelow ? { top: Math.max(bounds.top + margin, y - 10) - root.top }
        : { bottom: root.bottom - Math.min(bounds.bottom - margin, y + 10) }),
      maxHeight: Math.max(0, opensBelow ? bounds.bottom - y - margin : y - bounds.top - margin),
    });
  }

  useEffect(() => {
    closeMarkerCard();
    return cancelMarkerCardClose;
  }, [currentPage?.channel, effectiveMode, viewport, scale, closeMarkerCard, cancelMarkerCardClose]);

  const messageHandler = useRef<(event: MessageEvent) => void>(() => {});
  messageHandler.current = (event: MessageEvent) => {
    if (!currentPage || event.source !== frame.current?.contentWindow || event.origin !== 'null') return;
    const data: unknown = event.data;
    if (typeof data !== 'object' || data === null || !('channel' in data) || data.channel !== currentPage.channel
      || !('type' in data)) return;
    if (data.type === 'ready') {
      sendState(true);
    } else if (data.type === 'navigate' && effectiveMode === 'preview' && 'artifactVersionId' in data && typeof data.artifactVersionId === 'string') {
      if (currentPage.navigation.includes(data.artifactVersionId)) workspace.onSelectPath?.(data.artifactVersionId);
    } else if (data.type === 'cancelEdit' && effectiveMode === 'edit' && !editor?.locked) {
      editor?.cancel();
    } else if (data.type === 'editBounds' && effectiveMode === 'edit' && 'selector' in data && typeof data.selector === 'string'
      && 'left' in data && typeof data.left === 'number' && 'right' in data && typeof data.right === 'number'
      && 'top' in data && typeof data.top === 'number' && 'bottom' in data && typeof data.bottom === 'number'
      && [data.left, data.right, data.top, data.bottom].every(Number.isFinite)) {
      editBounds.current = { channel: currentPage.channel, selector: data.selector, left: data.left, right: data.right,
        top: data.top, bottom: data.bottom };
      placeInspector();
    } else if (data.type === 'selectionError' && effectiveMode !== 'preview') {
      setSelectionError(true);
    } else if (data.type === 'selected' && effectiveMode !== 'preview' && !editor?.locked && canComment && revision
      && 'selector' in data && 'point' in data && 'quote' in data && typeof data.quote === 'string' && data.quote.length <= 512
      && 'viewport' in data && typeof data.viewport === 'object' && data.viewport !== null
      && 'width' in data.viewport && 'height' in data.viewport && data.viewport.width === logical.width && data.viewport.height === logical.height) {
      const point = pointOf(data.point);
      const selector = selectorOf(data.selector);
      if (!point || !selector) return;
      setSelectionError(false);
      const elementTag = 'elementTag' in data && typeof data.elementTag === 'string'
        && /^[a-z][a-z0-9-]{0,40}$/i.test(data.elementTag) ? data.elementTag : undefined;
      interaction?.onComment({ contextType: 'VISUAL', sourceKey: dataSource.sourceKey ?? '', revision,
        ...(effectiveMode === 'edit' ? { edit: true } : {}),
        ...(elementTag ? { elementTag } : {}),
        ...('simpleText' in data ? { simpleText: data.simpleText === true } : {}),
        ...(currentPage.styleTokens ? { styleTokens: currentPage.styleTokens } : {}),
        visualContext: { ...selector, file_sha256: currentPage.hash, point, viewport: { ...logical }, quote: data.quote } });
    } else if (data.type === 'markerHover' && 'id' in data && typeof data.id === 'string'
      && markers.some(marker => marker.id === data.id) && 'point' in data) {
      const point = pointOf(data.point);
      const rect = frame.current?.getBoundingClientRect();
      if (point && rect) showMarkerCard([data.id], rect.left + rect.width * point.x, rect.top + rect.height * point.y);
    } else if (data.type === 'markerLeave' && 'id' in data && typeof data.id === 'string') {
      scheduleMarkerCardClose(data.id);
    }
  };
  useEffect(() => {
    const listener = (event: MessageEvent) => messageHandler.current(event);
    window.addEventListener('message', listener);
    return () => window.removeEventListener('message', listener);
  }, []);

  const imageMarkers = matchingMarkers.filter(marker => !marker.target.visualContext.element_id && !marker.target.visualContext.element_path);
  const showImageMarkerCard = (element: HTMLElement) => {
    const rect = element.getBoundingClientRect();
    showMarkerCard(imageMarkers.map(marker => marker.id), rect.left + rect.width / 2, rect.top + rect.height / 2);
  };
  const addImageComment = () => {
    if (!currentPage?.hash || !revision || !canComment) return;
    interaction?.onComment({ contextType: 'VISUAL', sourceKey: dataSource.sourceKey ?? '', revision,
      visualContext: { file_sha256: currentPage.hash, point: { x: 0.5, y: 0.5 }, viewport: { ...logical }, quote: '' } });
  };
  const imageCommentPosition = { position: 'absolute' as const, left: '50%', top: '50%', transform: 'translate(-50%, -50%)' };

  return (
    <div ref={workbench} data-testid="design-review-workbench" style={{ position: 'relative', display: 'flex', flexDirection: 'column', minHeight: 0, minWidth: 0, height: '100%' }}>
      {error && <Alert showIcon type="error" message={t(format === 'svg' ? 'code.previewError' : 'designReview.loadFailed')} description={error} />}
      {selectionError && <Alert showIcon type="warning" message={t('designReview.ambiguousAnchor')} />}
      {focusOnFile && currentPage && !verifiedFocus && <Alert showIcon type="warning" message={t('designReview.anchorUnavailable')}
        description={focus.target.visualContext.quote} />}
      {!error && !currentPage && <Spin />}
      <div ref={canvas} data-testid="design-review-canvas" onScroll={() => { closeMarkerCard(); placeInspector(); }}
        style={{ overflow: 'auto', minHeight: 0, minWidth: 0, flex: 1, background: 'var(--surface)' }}>
        {currentPage && !error && (
          <div style={{ boxSizing: 'border-box', padding: CANVAS_PADDING, display: 'grid', placeItems: 'center', width: 'max-content', minWidth: '100%', minHeight: '100%' }}>
            <div style={{ width: Math.ceil(logical.width * scale), height: Math.ceil(logical.height * scale), margin: '0 auto', background: 'white', overflow: 'hidden' }}>
              {currentPage.imageUrl ? <div data-testid="design-review-image" style={{ position: 'relative', width: logical.width, height: logical.height,
                transform: `scale(${scale})`, transformOrigin: 'top left' }}>
                <img src={currentPage.imageUrl} alt={path} style={{ display: 'block', width: '100%', height: '100%', objectFit: 'contain' }}
                  onError={() => setError(t('code.failedToLoadImage'))} />
                {effectiveMode === 'comment' ? <Button type="primary" icon={<PlusOutlined />} style={imageCommentPosition}
                  aria-label={t('designReview.addComment')} title={t('designReview.addComment')} onClick={addImageComment} />
                  : imageMarkers.length > 0 && <span className="design-review-image-marker" style={imageCommentPosition}
                    data-hgsdlc-marker={imageMarkers.length === 1 ? imageMarkers[0]?.id : undefined}
                    role="img" tabIndex={0} aria-label={imageMarkers.length === 1 ? imageMarkers[0]?.label : t('designReview.imageComments')}
                    onMouseEnter={event => showImageMarkerCard(event.currentTarget)} onMouseLeave={() => scheduleMarkerCardClose()}
                    onFocus={event => showImageMarkerCard(event.currentTarget)} onBlur={() => scheduleMarkerCardClose()}>
                    {imageMarkers.length > 1 ? imageMarkers.length : <CommentOutlined />}
                  </span>}
              </div> : <iframe key={currentPage.channel} ref={frame} data-testid="design-review-frame" title={t('designReview.previewTitle')}
                sandbox="allow-scripts" referrerPolicy="no-referrer" srcDoc={currentPage.srcDoc} onLoad={() => latestState.current(true)}
                style={{ display: 'block', border: 0, width: logical.width, height: logical.height, transform: `scale(${scale})`, transformOrigin: 'top left' }} />}
            </div>
          </div>
        )}
      </div>
      {markerCard && cardMarkers.length > 0 && <div ref={markerCardElement} className="design-review-marker-card" data-testid="design-review-marker-card"
        onMouseEnter={() => { markerCardHovered.current = true; cancelMarkerCardClose(); }}
        onMouseLeave={() => { markerCardHovered.current = false; scheduleMarkerCardClose(); }}
        onFocus={cancelMarkerCardClose}
        onBlur={event => { if (!event.currentTarget.contains(event.relatedTarget)) scheduleMarkerCardClose(); }}
        style={{ left: markerCard.left, top: markerCard.top, bottom: markerCard.bottom, width: markerCard.width, maxHeight: markerCard.maxHeight }}>
        {cardMarkers.flatMap(marker => [marker, ...(marker.replies ?? [])].map(message =>
          <div key={message.id} data-comment-id={message.id}
            className={`design-review-marker-message${message.id === marker.id ? '' : ' is-reply'}`}>
            <div className="design-review-marker-author"><CommentOutlined /> <strong>{message.author}</strong>{message.actions}</div>
            <div className="design-review-marker-body">{message.label}</div>
          </div>))}
      </div>}
      {effectiveMode === 'edit' && <div ref={inspector} role="region" aria-label={t('designReview.action')}
        className="design-review-marker-card" data-testid="design-review-properties"
        style={{ width: editing ? 'min(326px, calc(100% - 24px))' : 'max-content', maxWidth: 'calc(100% - 24px)',
          maxHeight: 'calc(100% - 80px)', padding: editing ? 12 : '6px 12px', pointerEvents: editing ? 'auto' : 'none' }}>
        {editing?.controls ?? <span>{t('designReview.selectForEdit')}</span>}
      </div>}
      <div data-testid="design-review-toolbar" style={{ display: 'flex', justifyContent: 'center', alignItems: 'center', flexShrink: 0,
        borderTop: '1px solid var(--border)', background: 'var(--surface)', padding: '6px 10px' }}>
        <Space size={6} wrap style={{ justifyContent: 'center' }}>
          <Popover placement="topRight" trigger="click" content={<div style={{ width: 220 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <Button size="small" icon={<MinusOutlined />} disabled={zoomPercent <= 10} aria-label={t('designReview.zoomOut')} onClick={() => adjustZoom(-10)} />
              <Slider style={{ flex: 1 }} min={10} max={200} step={5} value={Math.max(10, zoomPercent)} aria-label={t('designReview.zoom')}
                tooltip={{ formatter: value => `${value}%` }} onChange={value => setZoom(value / 100)} />
              <Button size="small" icon={<PlusOutlined />} disabled={zoomPercent >= 200} aria-label={t('designReview.zoomIn')} onClick={() => adjustZoom(10)} />
            </div>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span>{zoomPercent}%</span>
              <Button size="small" onClick={() => setZoom(null)}>{t('designReview.fitWidth')}</Button>
            </div>
          </div>}>
            <Button icon={<ZoomInOutlined />} aria-label={t('designReview.zoom')} title={t('designReview.zoom')} data-testid="design-review-zoom" />
          </Popover>
          <Dropdown placement="topRight" trigger={['hover', 'click']} menu={{
            selectable: true, selectedKeys: [viewport], onClick: ({ key }) => setViewport(key as Viewport),
            items: (Object.keys(VIEWPORTS) as Viewport[]).map(key => {
              const Icon = VIEWPORT_ICONS[key];
              return { key, icon: <Icon />, label: t(`designReview.${key}`) };
            }),
          }}>
            <Button icon={<DeviceIcon />} aria-label={t('designReview.viewport')} title={t(`designReview.${viewport}`)} data-testid="design-review-viewport" />
          </Dropdown>
          {canComment && <>
            <Button icon={<EyeOutlined />} aria-label={t('designReview.previewMode')} aria-pressed={effectiveMode === 'preview'} disabled={editor?.locked}
              type={effectiveMode === 'preview' ? 'primary' : 'default'} onClick={() => switchMode('preview')}>
              {t('designReview.previewMode')}
            </Button>
            <Button icon={<CommentOutlined />} aria-label={t('designReview.commentMode')} data-testid="design-review-mode" disabled={editor?.locked}
              aria-pressed={effectiveMode === 'comment'} type={effectiveMode === 'comment' ? 'primary' : 'default'}
              onClick={() => switchMode(effectiveMode === 'comment' ? 'preview' : 'comment')}>
              {t('designReview.commentMode')}
            </Button>
            {canEdit && <Button icon={<EditOutlined />} aria-label={t('designReview.editMode')} data-testid="design-review-edit" disabled={editor?.locked}
              aria-pressed={effectiveMode === 'edit'} type={effectiveMode === 'edit' ? 'primary' : 'default'}
              onClick={() => switchMode('edit')}>{t('designReview.editMode')}</Button>}
          </>}
        </Space>
      </div>
    </div>
  );
}
