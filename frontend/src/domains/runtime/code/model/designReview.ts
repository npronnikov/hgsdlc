import type { CodeRevisionMetadata, FileRevisionContext } from './types';
import { revisionContext, sameFile, selectionPath } from './selectionContext';

export interface DesignReviewPoint { x: number; y: number }
export interface DesignReviewViewport { width: number; height: number }

export const styleProperties = ['color', 'background-color', 'padding', 'margin', 'gap'] as const;
export type StyleProperty = typeof styleProperties[number];
export type StyleTokens = Partial<Record<StyleProperty, string[]>>;
export type VisualChange =
  | { type: 'replace_text'; old: string; new: string }
  | { type: 'set_style_token' | 'set_style_value'; property: StyleProperty; old: null; new: string };

export type VisualProposal = (VisualChange | { type: 'batch'; changes: VisualChange[] }) & { language?: 'ru' | 'en' };

export interface VisualReviewAnchor {
  operation?: VisualProposal;
  file_sha256: string;
  element_id?: string;
  element_path?: string;
  point: DesignReviewPoint;
  viewport: DesignReviewViewport;
  quote?: string;
  /** Read-only metadata on historical artifacts. */
  artifact_version_id?: string;
}

export interface VisualReviewTarget {
  contextType: 'VISUAL';
  selectedText?: never;
  sourceKey: string;
  revision: FileRevisionContext;
  visualContext: VisualReviewAnchor;
  /** Rendered element tag for the comment composer. The persisted anchor uses visualContext. */
  elementTag?: string;
  styleTokens?: StyleTokens;
  simpleText?: boolean;
  edit?: boolean;
}

export interface DesignReviewFocus {
  target: VisualReviewTarget;
  requestId: string;
}

export function visualRevision(metadata: CodeRevisionMetadata | null | undefined, sourceKey?: string): FileRevisionContext | undefined {
  const revision = revisionContext(metadata);
  return revision && { ...revision, sourceKey };
}

export function visualTargetMatches(target: VisualReviewTarget, revision: FileRevisionContext | undefined, hash: string): boolean {
  const previous = target.revision;
  if (!revision || !sameFile(previous, revision) || target.visualContext.file_sha256 !== hash) return false;
  if (previous.contextType === 'RUN_ARTIFACT' && revision.contextType === 'RUN_ARTIFACT') {
    return previous.artifactContext.content_sha256 === revision.artifactContext.content_sha256
      && previous.artifactContext.producer_node_execution_id === revision.artifactContext.producer_node_execution_id;
  }
  return previous.contextType !== 'RUN_ARTIFACT' && revision.contextType !== 'RUN_ARTIFACT'
    && previous.baseSha === revision.baseSha && previous.headSha === revision.headSha;
}

export function visualTargetPath(target: VisualReviewTarget): string { return selectionPath(target.revision); }

export function selectorKey(anchor: VisualReviewAnchor): string {
  return anchor.element_id ? 'id:' + anchor.element_id : anchor.element_path ? 'path:' + anchor.element_path : 'image';
}
