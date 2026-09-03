/**
 * Отображаемые имена user-файлов прогона: manifest-путь → имя, которое
 * видел пользователь при загрузке (без .hgsdlc/user_ctx/ и суффиксов
 * экстрактов docx/doc→.md; листовые csv <лист>.<имя книги>.csv самодостаточны;
 * .docx.txt/.xlsx.csv — экстракты старых манифестов до разбиения на листы).
 */

const USER_CTX_PREFIX = '.hgsdlc/user_ctx/';

export function displayUserName(path: string): string {
  const stored = path.startsWith(USER_CTX_PREFIX) ? path.slice(USER_CTX_PREFIX.length) : path;
  if (stored.endsWith('.txt') && stored.slice(0, -'.txt'.length).endsWith('.docx')) {
    return stored.slice(0, -'.txt'.length);
  }
  if (stored.endsWith('.csv') && stored.slice(0, -'.csv'.length).endsWith('.xlsx')) {
    return stored.slice(0, -'.csv'.length);
  }
  if (stored.endsWith('.md') && (stored.slice(0, -'.md'.length).endsWith('.docx')
    || stored.slice(0, -'.md'.length).endsWith('.doc'))) {
    return stored.slice(0, -'.md'.length);
  }
  return stored;
}
