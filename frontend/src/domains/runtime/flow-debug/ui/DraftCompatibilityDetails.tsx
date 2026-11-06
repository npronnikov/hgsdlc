import { Alert, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { DebugContinuationOptions } from '@domains/runtime/flow-debug';
import { summarizeDraftChanges, type FlowNodeSummary } from '../lib/draftCompatibility';

const { Text } = Typography;

export interface DraftCompatibilityDetailsProps {
  options: DebugContinuationOptions;
  runNodes: FlowNodeSummary[] | null;
  draftNodes: FlowNodeSummary[] | null;
}

export function DraftCompatibilityDetails({ options, runNodes, draftNodes }: DraftCompatibilityDetailsProps): JSX.Element {
  const { t } = useTranslation();
  const changes = summarizeDraftChanges(options.changed_paths || [], runNodes, draftNodes);
  const reason = options.reason
    ? t(`flowDebug.continuationReasons.${options.reason}`, { defaultValue: t('flowDebug.continuationReasonGeneric') })
    : t('flowDebug.continuationIncompatibleHint');

  return (
    <div className="debug-draft-compatibility-details">
      <Alert type="warning" showIcon message={reason} />
      {changes.length > 0 && (
        <>
          <Text strong>{t('flowDebug.compatibilityChangesTitle')}</Text>
          <ul>
            {changes.map(({ key, names }) => (
              <li key={key}>{t(`flowDebug.compatibilityChanges.${key}`, { names })}</li>
            ))}
          </ul>
        </>
      )}
      {options.changed_paths?.length > 0 && (
        <details>
          <summary>{t('flowDebug.compatibilityTechnicalDetails')}</summary>
          <ul className="debug-draft-compatibility-paths">
            {options.changed_paths.map((path) => <li key={path}><code>{path}</code></li>)}
          </ul>
        </details>
      )}
    </div>
  );
}
