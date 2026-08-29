import { describe, expect, it } from 'vitest';

import { emptyFlow } from '../model';
import { flowResponseToMetaPatch } from './flowApi';

describe('flowResponseToMetaPatch', () => {
  it('applies explicit empty and null values instead of reviving stale metadata', () => {
    const previous = {
      ...emptyFlow,
      flowId: 'flow-a',
      title: 'Old title',
      description: 'Old description',
      teamCode: 'OLD',
      tags: ['old'],
      responseSchema: '{"old":true}',
    };

    const next = flowResponseToMetaPatch({
      flow_id: 'flow-b',
      title: '',
      description: null,
      team_code: null,
      tags: null,
      response_schema: null,
    } as never, previous);

    expect(next).toMatchObject({
      flowId: 'flow-b',
      title: '',
      description: '',
      teamCode: '',
      tags: [],
      responseSchema: '',
    });
  });

  it('preserves fields omitted by a partial save response', () => {
    const previous = {
      ...emptyFlow,
      flowId: 'flow-a',
      title: 'Local title',
      description: 'Local description',
      tags: ['local'],
    };

    expect(flowResponseToMetaPatch({
      flow_id: 'flow-a',
      version: '1.1',
      resource_version: 4,
    }, previous)).toMatchObject({
      flowId: 'flow-a',
      title: 'Local title',
      description: 'Local description',
      tags: ['local'],
    });
  });
});
