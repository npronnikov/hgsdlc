const USER_REQUEST_PREVIEW_LIMIT = 150;

export function formatRunConsoleUserRequest(value) {
  const normalized = String(value || '').trim();
  if (!normalized) {
    return 'N/A';
  }
  if (normalized.length <= USER_REQUEST_PREVIEW_LIMIT) {
    return normalized;
  }
  return `${normalized.slice(0, USER_REQUEST_PREVIEW_LIMIT)}...`;
}
