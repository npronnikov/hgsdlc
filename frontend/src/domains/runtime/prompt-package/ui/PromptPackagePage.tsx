/**
 * Перенос frontend/src/pages/PromptPackage.jsx (21 строка) — 1:1, без изменения контракта.
 * Тривиальная страница: статичный текст заголовка + образец system_header. Сети нет,
 * data-testid в v1 тоже не было — здесь их нет (R9 1:1).
 */

import { Card, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { StatusTag } from '@shared/index';

const { Title } = Typography;

export function PromptPackagePage(): JSX.Element {
  const { t } = useTranslation();
  return (
    <div>
      <div className="page-header">
        <Title level={3} style={{ margin: 0 }}>{t('route.promptPackage')}</Title>
        <StatusTag value="AI" />
      </div>
      <Card>
        <div className="prompt-section">
          <div className="prompt-title">system_header</div>
          <pre className="code-block">You are a coding agent...</pre>
        </div>
      </Card>
    </div>
  );
}

export default PromptPackagePage;
