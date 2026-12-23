/**
 * TaskSection — блок «Задача пользователя» консоли запуска: ЧТО делаем. Первая
 * секция формы после строки поиска конфигураций: описание задачи (feature
 * request) и приложенные файлы. Проект, флоу и прочие параметры —
 * предустановленные множества платформы, они живут в секции
 * «Launch Parameters» ниже; сохранённые именованные конфигурации подставляют
 * именно её.
 *
 * DOM-контракт: композер переехал из ParamsSection без изменения имён
 * form-полей (feature_request, user_files, prev_user_files) и классов.
 */

import type { UseRunLaunchResult } from '../hooks';
import { FeatureRequestComposer } from './ParamsSection';

interface TaskSectionProps {
  vm: UseRunLaunchResult;
  compact?: boolean;
}

export function TaskSection({ vm, compact }: TaskSectionProps): JSX.Element {
  return <FeatureRequestComposer vm={vm} compact={compact} />;
}
