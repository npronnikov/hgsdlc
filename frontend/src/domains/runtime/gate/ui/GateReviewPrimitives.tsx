import type { SVGProps } from 'react';
import { DeleteOutlined } from '@ant-design/icons';
import { Button, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { GateReviewComment, GateReviewReply } from '../model/commentTypes';
import type { UseGateReviewCommentsResult } from '../hooks/useGateReviewComments';

type ReviewIconName = 'check' | 'close' | 'user' | 'comment' | 'takeover' | 'down' | 'right' | 'file' | 'clock';

/** The outline icons used by the approved review concept. */
export function GateReviewIcon({ name, className, ...props }: SVGProps<SVGSVGElement> & { name: ReviewIconName }) {
  const paths = {
    check: <path d="m5 12 4 4L19 6" />,
    close: <path d="m6 6 12 12M18 6 6 18" />,
    user: <><circle cx="12" cy="8" r="4" /><path d="M4 21v-2a8 8 0 0 1 16 0v2" /></>,
    comment: <path d="M21 4H3v13h5l4 4v-4h9z" />,
    takeover: <path d="m8 5-6 7 6 7m8-14 6 7-6 7m-3-16-2 18" />,
    down: <path d="m6 9 6 6 6-6" />,
    right: <path d="m9 6 6 6-6 6" />,
    file: <path d="M14 2H5v20h14V7zM14 2v6h5M8 12h8M8 16h6" />,
    clock: <><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" /></>,
  };
  return <svg className={`gate-review-outline-icon${className ? ` ${className}` : ''}`} viewBox="0 0 24 24" fill="none" stroke="currentColor"
    strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false" {...props}>
    {paths[name]}
  </svg>;
}

export function GateReviewAvatar({ name }: { name: string }) {
  const initials = name.trim().split(/[\s._-]+/).filter(Boolean).slice(0, 2).map((part) => Array.from(part)[0]).join('').toUpperCase();
  return <span className="gate-review-avatar" aria-hidden="true">{initials}</span>;
}

export function GateReviewDeleteButton({ message, controller }: {
  message: GateReviewComment | GateReviewReply;
  controller?: UseGateReviewCommentsResult;
}) {
  const { t } = useTranslation();
  if (!controller?.canDelete?.(message)) return null;
  const error = controller.deleteErrors[message.id];
  const hasReplies = 'replies' in message && !!message.replies?.length;
  return <>
    <Button type="text" danger size="small" icon={<DeleteOutlined />} aria-label={t('common.delete')}
      title={t(hasReplies ? 'gate.review.comments.cannotDeleteWithReplies' : 'common.delete')}
      onClick={() => void controller.deleteMessage(message)}
      disabled={hasReplies || !controller.canCreateReply} loading={controller.deletingId === message.id} />
    {error && <Typography.Text type="danger" role="alert">{error.message}</Typography.Text>}
  </>;
}
