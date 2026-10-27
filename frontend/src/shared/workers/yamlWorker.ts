/**
 * Entry yaml-воркера (monaco-yaml). Отдельный файл в src, а не прямой
 * ?worker-импорт пакета: vite в dev отдаёт CJS-транзитивные зависимости пакета
 * (path-browserify) без преобразования — 'module is not defined' убивает
 * загрузку воркера. Через исходниковый entry импорт уходит в dep-оптимизатор
 * и собирается в ESM-чанк с заинлайненными CJS-зависимостями.
 */
import 'monaco-yaml/yaml.worker.js';
