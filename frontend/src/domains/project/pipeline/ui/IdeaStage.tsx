/**
 * IdeaStage — state-less блок заголовка ("What are we inventing today?").
 * Порт дословный render-блока `.vp-entry-headline` из pages/ProductPipelineMvp.jsx.
 */

import { Typography } from 'antd';
import { useTranslation } from 'react-i18next';

const { Title, Text } = Typography;

interface IdeaStageProps {
  isHeadlineHidden: boolean;
  keepHeadlineSpaceOnStop: boolean;
  shouldRender: boolean;
}

export function IdeaStage({
  isHeadlineHidden,
  keepHeadlineSpaceOnStop,
  shouldRender,
}: IdeaStageProps): JSX.Element | null {
  const { t } = useTranslation();
  if (!shouldRender) {
    return null;
  }
  return (
    <div
      className={`vp-entry-headline ${isHeadlineHidden ? 'is-hidden' : ''} ${keepHeadlineSpaceOnStop ? 'is-return-prepared' : ''}`}
    >
      <Title level={2} className="vp-entry-title">
        {t('pipeline.headline')}
      </Title>
      <Text className="vp-entry-subtitle">
        {t('pipeline.subtitle')}
      </Text>
    </div>
  );
}
