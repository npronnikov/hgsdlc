import { useMemo } from 'react';
import { Alert } from 'antd';
import { useTranslation } from 'react-i18next';
import { MermaidBlock } from '@shared/index';
import { dbmlToMermaid } from '../model/dbmlToMermaid';

export default function DbmlPreview({ content }: { content: string }): JSX.Element {
  const { t } = useTranslation();

  const parsed = useMemo(() => {
    try {
      return { result: dbmlToMermaid(content), error: null };
    } catch (err) {
      return { result: null, error: (err as Error)?.message };
    }
  }, [content]);

  if (!parsed.result) {
    return (
      <Alert
        type="error"
        showIcon
        message={t('code.previewError')}
        description={parsed.error || t('code.invalidDbml')}
      />
    );
  }
  const { chart, warnings } = parsed.result;
  return (
    <div>
      {warnings.length > 0 && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 8 }}
          message={t('code.dbmlSkipped')}
          description={warnings.join(' ')}
        />
      )}
      <MermaidBlock chart={chart} />
    </div>
  );
}
