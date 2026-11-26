import { Button, type ButtonProps } from 'antd';
import { useHref, useLinkClickHandler, type To } from 'react-router-dom';
import type { MouseEvent } from 'react';

export interface RouterButtonProps extends Omit<ButtonProps, 'href' | 'target'> {
  to: To;
  replace?: boolean;
}

/** AntD styling with a real router-aware anchor and native browser gestures. */
export function RouterButton({ to, replace, disabled, loading, onClick, ...props }: RouterButtonProps) {
  const href = useHref(to);
  const follow = useLinkClickHandler<HTMLAnchorElement>(to, { replace });
  if (disabled || loading) return <Button {...props} disabled={disabled} loading={loading} />;
  return <Button {...props} href={href} onClick={(event) => {
    onClick?.(event);
    if (!event.defaultPrevented) follow(event as MouseEvent<HTMLAnchorElement>);
  }} />;
}
