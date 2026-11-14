import base from './playwright.config.js';

// Локальный «slow-motion» конфиг для наблюдения за прогоном.
// Наследует весь базовый конфиг (baseURL, storageState, projects, trace…), добавляя:
//  - slowMo: пауза ПЕРЕД каждым action-методом (click / fill / check / select / …),
//    НЕ перед ассертами и waitFor. Это и есть «ожидание между шагами».
//    Настраивается через env SLOWMO (мс); по умолчанию 5000 = 5с.
//  - headless:false: браузер виден (эквивалент --headed).
//  - timeout: slowMo удлиняет тест — лимит на тест поднят с 30 с (по умолчанию) до 180 с.
//
// Запуск:
//   npx playwright test --config=playwright.slow.config.js flow-happy-journey
//   SLOWMO=2000 npx playwright test --config=playwright.slow.config.js flow-happy-journey
// Этот файл — локальная утилита, в CI не используется.
const slowMo = process.env.SLOWMO != null ? Number(process.env.SLOWMO) : 5000;

export default {
  ...base,
  timeout: 180000,
  use: {
    ...base.use,
    headless: false,
    launchOptions: { ...base.use?.launchOptions, slowMo },
  },
};
