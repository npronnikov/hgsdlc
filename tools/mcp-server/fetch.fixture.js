globalThis.fetch = async (url, options) => {
  const body = JSON.parse(options.body);
  if (url.toString() !== 'http://127.0.0.1:8080/api/flows/validate' ||
      options.method !== 'POST' ||
      options.headers.Authorization !== 'Bearer test-token' ||
      options.headers['Content-Type'] !== 'application/json' ||
      !['id: good\n', 'id: bad\n'].includes(body.flow_yaml)) {
    return new Response('', { status: 400 });
  }
  const invalid = body.flow_yaml === 'id: bad\n';
  return Response.json({
    status: 'ok',
    data: {
      valid: !invalid,
      errors: invalid ? ['Unreachable node: unused'] : [],
      normalized_assignments: invalid ? {} : { review: { assignee: 'PRODUCT_OWNER' } },
    },
  });
};
