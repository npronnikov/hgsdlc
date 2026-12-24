import type { ReactNode } from 'react';
import type { DesignReviewFocus, VisualProposal, VisualReviewTarget } from '../model/designReview';

export interface DesignReviewMarkerMessage {
  id: string;
  label: string;
  author: string;
  actions?: ReactNode;
}

export interface DesignReviewMarker extends DesignReviewMarkerMessage {
  target: VisualReviewTarget;
  replies?: readonly DesignReviewMarkerMessage[];
}

export interface DesignReviewInteraction {
  canComment: boolean;
  editor?: {
    target: VisualReviewTarget;
    controls: ReactNode;
    locked: boolean;
    cancel: () => void;
    preview?: VisualProposal;
  };
  previewChanges?: boolean;
  markers: readonly DesignReviewMarker[];
  focus?: DesignReviewFocus;
  onComment: (target: VisualReviewTarget) => void;
}
