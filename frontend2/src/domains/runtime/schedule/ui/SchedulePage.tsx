/**
 * SchedulePage — композитор страницы расписаний.
 * Порт 1:1 из frontend/src/pages/Schedule.jsx (return JSX, ~360 строк) на доменную архитектуру.
 *
 * Декомпозиция GOD-страницы (1103 строк) на List/Form/Detail:
 *   - ScheduleListSection:   фильтры в шапке + summary-карточки + таблица
 *   - ScheduleFormSection:   модальная форма создания/редактирования
 *   - ScheduleDetailSection: read-only панель деталей (extension-point; не в v1)
 *
 * Машиная граница ui→api: страница не делает apiRequest — только через useSchedule (→ api/).
 *
 * R9 DOM-контракт: классы `cards-page`, `schedule-page`, `requests-page` сохранены
 * на корневом div (как в v1). ScheduleDetailSection намеренно НЕ монтируется в композиторе —
 * иначе был бы добавлен новый DOM, не существовавший в v1 (R9: 1:1).
 */

import { useSchedule } from '../hooks';
import { ScheduleListSection } from './ScheduleListSection';
import { ScheduleFormSection } from './ScheduleFormSection';

export function SchedulePage(): JSX.Element {
  const vm = useSchedule();

  return (
    <div className="cards-page schedule-page requests-page">
      <ScheduleListSection vm={vm} />
      <ScheduleFormSection vm={vm} />
    </div>
  );
}
