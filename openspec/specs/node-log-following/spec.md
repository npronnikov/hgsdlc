# node-log-following Specification

## Purpose

Просмотр логов выбранной попытки выполнения позволяет следить за последним выводом без ручного доскролла и читать предыдущие строки без потери позиции при поступлении новых данных.

## Requirements

### Requirement: Opening a log starts at its end

Просмотрщик SHALL при открытии логов выбранной попытки показывать конец доступного текста. Для выполняющейся попытки SHALL включаться слежение за новыми данными; для завершённой SHALL выполняться однократный переход с последующей свободной прокруткой.

#### Scenario: Open an existing log
- **WHEN** пользователь открывает логи попытки с текстом, превышающим высоту панели
- **THEN** после загрузки и готовности панели виден конец текста без ручной прокрутки
- **AND** слежение включено только для выполняющейся попытки

#### Scenario: First data arrives after an empty log
- **WHEN** открытый пустой лог получает первую порцию данных, превышающую высоту панели
- **THEN** просмотрщик показывает конец полученного текста

### Requirement: Following keeps the actual text end visible

При включённом слежении просмотрщик SHALL после каждого обновления данных и завершения пересчёта размеров показывать фактический конец текста. Рост содержимого SHALL NOT самостоятельно отключать слежение. Конец текста SHALL оставаться доступным для чтения без перекрытия элементами управления или индикатором выполнения.

#### Scenario: Several large chunks arrive
- **WHEN** во время слежения последовательно поступают несколько порций, каждая из которых может превышать высоту панели
- **THEN** после обработки последней порции виден конец актуального текста и ручной доскролл не требуется

#### Scenario: The final logical line grows without a newline
- **WHEN** во время слежения последняя строка дополняется без перевода строки и переносится на дополнительные экранные строки
- **THEN** виден конец последней экранной строки

#### Scenario: Execution finishes with a final chunk
- **WHEN** во время слежения поступает последняя порция лога одновременно с завершением выполнения
- **THEN** виден конец этой порции, даже если последующих обновлений больше не будет

#### Scenario: Panel size changes or a hidden panel becomes visible
- **WHEN** при включённом слежении меняется размер панели либо панель становится видимой после получения данных в скрытом состоянии
- **THEN** после пересчёта переносов и размеров виден актуальный конец текста

### Requirement: Reading history preserves the reading position

Просмотрщик SHALL при первом ручном вертикальном движении вверх приостанавливать слежение независимо от расстояния до конца, включая смещения меньше высоты одной экранной строки и ровно на одну строку. Это правило SHALL применяться к прокрутке колесом или тачпадом, клавиатурой и перетаскиванием полосы прокрутки, как во время выполнения, так и после завершения. Последующие порции данных SHALL сохранять текущую позицию чтения, включая выделенный текст, без перехода к началу или концу лога. Обычное изменение размеров SHALL NOT само по себе возвращать пользователя к последним строкам. Программные перемещения при обновлении текста, переносах, изменении размеров и автоматическом следовании SHALL NOT считаться ручным движением вверх.

#### Scenario: User reads older output while logging continues
- **WHEN** пользователь прокручивает вверх, выделяет текст, а затем поступают новые порции лога
- **THEN** ранее читаемый участок и выделение сохраняются
- **AND** новые данные добавляются без принудительного перехода вниз

#### Scenario: User scrolls up while automatic movement is pending
- **WHEN** после поступления данных пользователь уходит вверх до выполнения запланированной автопрокрутки, в том числе на расстояние не больше высоты одной экранной строки
- **THEN** отложенная автопрокрутка не возвращает пользователя вниз
- **AND** слежение остаётся приостановленным

#### Scenario: First small upward movement from the end
- **WHEN** при включённом слежении пользователь смещает просмотр вверх от конца меньше чем на одну экранную строку или ровно на одну строку
- **THEN** первое движение приостанавливает слежение и открывает кнопку «В конец лога»
- **AND** достигнутая позиция сохраняется без возврата вниз

#### Scenario: Repeated small movements inside the end region
- **WHEN** пользователь делает несколько небольших движений вверх, оставаясь в пределах одной строки от конца
- **THEN** каждое движение позволяет продолжить чтение истории
- **AND** близость к концу не возобновляет слежение и не отменяет движения

#### Scenario: Keyboard scroll of a completed log
- **WHEN** пользователь прокручивает завершённый лог вверх на одну экранную строку клавиатурой
- **THEN** позиция остаётся выше конца и слежение приостанавливается без повторных попыток

#### Scenario: Automatic geometry changes while following
- **WHEN** при включённом слежении обновление текста, переносы или изменение размеров программно изменяют позицию просмотра
- **THEN** эти изменения не приостанавливают слежение
- **AND** после пересчёта размеров виден актуальный конец текста

### Requirement: Following can be resumed explicitly or by returning to the end

Просмотрщик SHALL показывать плавающую кнопку со стрелкой вниз и локализованным доступным названием «В конец лога» только когда просмотр находится выше фактического конца. Внизу кнопка SHALL исчезать, включая достижение низа из-за изменения размеров. Нажатие SHALL показывать конец и возвращать фокус редактору; во время выполнения оно SHALL возобновлять слежение. Ручной возврат к фактическому концу выполняющегося лога SHALL включать слежение без дополнительного скачка. Приближение к концу SHALL NOT вызывать притягивания ни в выполняющемся, ни в завершённом логе. Завершённый лог SHALL после первоначального перехода к концу поддерживать свободную прокрутку без автоматического следования.

#### Scenario: Jump to the latest output
- **WHEN** пользователь нажимает плавающую стрелку мышью или клавиатурой
- **THEN** показан конец лога, кнопка скрыта и фокус находится в редакторе
- **AND** новые порции выполняющегося лога удерживаются в поле зрения

#### Scenario: Scroll back to the end manually
- **WHEN** пользователь вручную достигает фактического конца выполняющегося лога
- **THEN** кнопка скрывается и следующие порции автоматически показываются
- **AND** сама ручная прокрутка не дополняется программным скачком

#### Scenario: Reverse direction near the end
- **WHEN** пользователь меняет направление на вниз, оставаясь в пределах одной строки выше конца
- **THEN** достигнутая вручную позиция сохраняется, а кнопка остаётся видимой

#### Scenario: Completed log does not snap or follow
- **WHEN** пользователь прокручивает завершённый лог вниз и останавливается чуть выше конца
- **THEN** просмотр не притягивается к последним строкам
- **AND** достижение самого конца скрывает кнопку, но не включает автоматическое следование

#### Scenario: Resizing clamps paused history to the end
- **WHEN** размер панели меняется и paused-просмотр оказывается внизу
- **THEN** кнопка скрывается, но слежение остаётся приостановленным
- **AND** поступление новых данных сохраняет позицию и снова показывает кнопку, если конец ниже viewport

#### Scenario: Horizontal scrolling near the end
- **WHEN** пользователь прокручивает только по горизонтали выше конца
- **THEN** слежение остаётся приостановленным и кнопка остаётся видимой

### Requirement: Log identities have independent following lifecycles

При смене запуска, выбранной ноды, попытки выполнения или источника stdout/stderr просмотрщик SHALL начинать показ нового лога с конца. Для выполняющейся попытки SHALL включаться слежение, для завершённой SHALL выполняться однократный переход без последующего автоматического следования. Позиция чтения и отложенная прокрутка предыдущего лога SHALL NOT применяться к новому. Оба источника SHALL поддерживать одинаковые правила слежения и чтения истории.

#### Scenario: Select another execution while reading history
- **WHEN** пользователь читает историю одной попытки и выбирает другую попытку, ноду или запуск
- **THEN** после загрузки нового лога виден его конец и режим соответствует состоянию выполнения новой попытки
- **AND** отложенные действия предыдущего просмотра не изменяют новую позицию

#### Scenario: Switch stdout and stderr
- **WHEN** пользователь переключает доступный источник лога
- **THEN** выбранный источник открывается с конца с режимом, соответствующим состоянию выполнения
- **AND** последующие обновления невыбранного источника не перемещают текущий просмотр

### Requirement: Shared log views behave consistently

Консоль запусков и отладчик флоу SHALL поддерживать одинаковые правила просмотра. Плавающая кнопка SHALL иметь визуальный размер 32×32 px, область нажатия 40×40 px и визуальные отступы 16 px от низа области просмотра и вертикального скроллбара, не перекрывая полосу прокрутки. Отдельная строка под кнопку SHALL отсутствовать; её появление SHALL NOT уменьшать высоту логов. Переключатель stdout/stderr и состояние выполнения SHALL оставаться доступны в существующей строке вкладок. Кнопка SHALL поддерживать светлую/тёмную темы, hover, active, видимый keyboard focus и подсказку. Остальные readonly-вкладки SHALL сохранять прежнее поведение.

#### Scenario: Follow a log in the flow debugger
- **WHEN** пользователь читает логи и возвращается к концу в отладчике
- **THEN** поведение совпадает с консолью запусков

#### Scenario: Floating button appears without consuming a row
- **WHEN** пользователь уходит вверх в логах
- **THEN** стрелка появляется в правом нижнем углу без изменения высоты редактора
- **AND** источник и индикатор выполнения находятся в строке вкладок

#### Scenario: Inspect another node information tab
- **WHEN** пользователь открывает вкладку, отличную от логов
- **THEN** контролы логов не отображаются и не управляют прокруткой этой вкладки

### Requirement: Jump control tooltip waits for sustained hover

The floating jump-to-end control SHALL begin displaying its tooltip after two seconds of continuous hover and SHALL reveal it with a subtle entrance animation. Its accessible name and keyboard activation SHALL remain available immediately while the control is visible.

#### Scenario: Sustained hover reveals the tooltip
- **WHEN** the pointer remains over the visible control
- **THEN** the tooltip remains hidden for the first two seconds
- **AND** after that delay its entrance animation begins

#### Scenario: Leaving cancels pending display
- **WHEN** the pointer leaves before the two-second delay expires
- **THEN** the tooltip does not appear from that hover
- **AND** a subsequent hover starts a fresh two-second delay

#### Scenario: Unavailable control cancels tooltip display
- **WHEN** the control hides, is activated, its log identity changes, or the log viewer closes
- **THEN** its open tooltip closes and any pending appearance is cancelled
- **AND** that pending appearance cannot open a tooltip for a hidden control or another log

### Requirement: Jump control visibility transitions are subtle and reversible

The floating jump-to-end control SHALL animate between opacity zero at a 6px downward offset and opacity one at its resting position over 160ms with ease-out timing. It SHALL animate background and border color changes over 120ms with ease-out timing. These effects SHALL preserve its existing visual size, click target, scrollbar-relative placement, editor viewport size, and log-following behavior in the run console and debugger.

#### Scenario: Leaving and reaching the log end
- **WHEN** the user moves away from the end of a scrollable log
- **THEN** the control fades and slides into its resting position
- **WHEN** the user reaches the actual end again
- **THEN** the control fades and slides out without snapping or animating the log scroll position

#### Scenario: A hiding control cannot intercept input
- **WHEN** the control starts hiding
- **THEN** it immediately stops accepting pointer and keyboard activation and leaves the Tab order
- **AND** after the transition it is visually hidden
- **AND** activating the visible control retains the existing return of focus to the log editor

#### Scenario: Rapid visibility reversals settle on current log position
- **WHEN** scrolling reverses the visibility condition before an animation finishes
- **THEN** the transition proceeds from the current visual state toward the latest requested state
- **AND** no stale animation completion hides a control that should be visible

#### Scenario: Hover styling works in both themes
- **WHEN** the visible control is hovered in the light or dark theme
- **THEN** background and border colors transition smoothly with a restrained green accent
- **AND** the arrow and keyboard focus indicator remain distinguishable

### Requirement: Jump control presentation respects reduced motion

When reduced motion is requested, the control and its tooltip SHALL change visibility without motion or fades while retaining the two-second tooltip delay and the same scrolling and interaction behavior.

#### Scenario: Reduced motion preference
- **WHEN** reduced motion is enabled and the control visibility changes or a tooltip delay expires
- **THEN** the requested visual state takes effect without a transition
- **AND** hidden controls and cancelled tooltips remain unavailable
