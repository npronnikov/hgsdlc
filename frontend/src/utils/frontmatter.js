export function splitMarkdownFrontmatter(markdown = '') {
  const normalized = markdown.replace(/\r\n/g, '\n').replace(/\r/g, '\n');
  const lines = normalized.split('\n');
  if (lines.length === 0 || lines[0].trim() !== '---') {
    return { frontmatter: null, body: markdown };
  }
  let endIndex = -1;
  for (let i = 1; i < lines.length; i += 1) {
    if (lines[i].trim() === '---') {
      endIndex = i;
      break;
    }
  }
  if (endIndex === -1) {
    return { frontmatter: null, body: markdown };
  }
  const frontmatter = lines.slice(1, endIndex).join('\n').trimEnd();
  const body = lines.slice(endIndex + 1).join('\n');
  return { frontmatter, body };
}

export function extractFrontmatterId(markdown) {
  if (!markdown) {
    return null;
  }
  const { frontmatter } = splitMarkdownFrontmatter(markdown);
  if (!frontmatter) {
    return null;
  }
  const lines = frontmatter.split('\n');
  for (let i = 0; i < lines.length; i += 1) {
    const line = lines[i];
    const separatorIndex = line.indexOf(':');
    if (separatorIndex === -1) {
      continue;
    }
    const key = line.slice(0, separatorIndex).trim();
    if (key !== 'id') {
      continue;
    }
    return line.slice(separatorIndex + 1).trim().replace(/^"|"$/g, '');
  }
  return null;
}
