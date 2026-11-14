import { useEffect, useState } from 'react';
import { Button, Popover, Space } from 'antd';
import { CheckCircleOutlined, ClockCircleOutlined, ExclamationCircleOutlined, LoadingOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

interface Props {
  loading: boolean;
  checking: boolean;
  hasResult: boolean;
  error: string | null;
  problemCount: number;
  problemsVisible: boolean;
  onToggleProblems: () => void;
  onRetry: () => void;
}

export function FlowValidationStatus({ loading, checking, hasResult, error, problemCount,
  problemsVisible, onToggleProblems, onRetry }: Props): JSX.Element {
  const { t } = useTranslation();
  const [slowRequest, setSlowRequest] = useState(false);
  useEffect(() => {
    setSlowRequest(false);
    if (!checking) return;
    const timer = setTimeout(() => setSlowRequest(true), 300);
    return () => clearTimeout(timer);
  }, [checking]);
  const showSpinner = checking && slowRequest;
  const label = error ? t('flowEditor.validationUnavailable')
    : problemCount ? t('flowEditor.validationErrorCount', { count: problemCount })
      : showSpinner ? t('flowEditor.validationLoading')
        : loading ? t('flowEditor.validationChanged')
          : hasResult ? t('flowEditor.validationChecked') : t('flowEditor.validationNotChecked');
  const title = error || (loading && hasResult ? t('flowEditor.validationUpdating') : label);
  const icon = showSpinner ? <LoadingOutlined spin aria-hidden="true" />
    : error || problemCount ? <ExclamationCircleOutlined aria-hidden="true" />
      : loading || !hasResult ? <ClockCircleOutlined aria-hidden="true" /> : <CheckCircleOutlined aria-hidden="true" />;
  const button = <button type="button" className="flow-validation-status-button" title={title}
    disabled={!error && !problemCount && !problemsVisible}
    aria-label={error ? t('flowEditor.validationUnavailable') : problemCount || problemsVisible ? t('flowEditor.validationShowErrors') : label}
    aria-controls={!error && (problemCount || problemsVisible) ? 'flow-validation-problems' : undefined}
    aria-expanded={!error && (problemCount || problemsVisible) ? problemsVisible : undefined}
    onClick={error ? undefined : onToggleProblems}>
    {icon}<span className="flow-validation-status-label">{label}</span>
  </button>;

  return <div className={`flow-validation-status${error || problemCount ? ' has-errors' : !loading && hasResult ? ' is-checked' : ''}`}
    role="status" aria-live="polite" aria-atomic="true">
    {error ? <Popover trigger="click" placement="bottomRight" content={
      <div className="flow-validation-status-error">
        <p>{error}</p>
        <Space>
          <Button size="small" onClick={onRetry}>{t('common.retry')}</Button>
          {problemCount > 0 && <Button size="small" onClick={onToggleProblems}>{t('flowEditor.validationShowErrors')}</Button>}
        </Space>
      </div>
    }>{button}</Popover> : button}
  </div>;
}
