import { describe, it, expect } from 'vitest';

import { filterScheduleFlowsByRuntimeAgent } from './scheduleFlows';
import type { PipelineFlow } from './pipelineApi';

describe('schedule flow filtering', () => {
  it('keeps only published active flows matching the runtime coding agent', () => {
    expect(
      filterScheduleFlowsByRuntimeAgent(
        [
          { flow_id: '1', canonical_name: 'flow.qwen', status: 'published', lifecycle_status: 'active', coding_agent: 'qwen' },
          { flow_id: '2', canonical_name: 'flow.claude', status: 'published', lifecycle_status: 'active', coding_agent: 'claude' },
          { flow_id: '3', canonical_name: 'flow.qwen.draft', status: 'draft', lifecycle_status: 'active', coding_agent: 'qwen' },
          { flow_id: '4', canonical_name: 'flow.qwen.archived', status: 'published', lifecycle_status: 'archived', coding_agent: 'qwen' },
        ] as PipelineFlow[],
        'qwen',
      ),
    ).toEqual([
      { flow_id: '1', canonical_name: 'flow.qwen', status: 'published', lifecycle_status: 'active', coding_agent: 'qwen' },
    ]);
  });

  it('does not apply agent filtering when runtime coding agent is absent', () => {
    expect(
      filterScheduleFlowsByRuntimeAgent(
        [
          { flow_id: '1', canonical_name: 'flow.qwen', status: 'published', lifecycle_status: 'active', coding_agent: 'qwen' },
          { flow_id: '2', canonical_name: 'flow.claude', status: 'published', lifecycle_status: 'active', coding_agent: 'claude' },
        ] as PipelineFlow[],
        null,
      ),
    ).toEqual([
      { flow_id: '1', canonical_name: 'flow.qwen', status: 'published', lifecycle_status: 'active', coding_agent: 'qwen' },
      { flow_id: '2', canonical_name: 'flow.claude', status: 'published', lifecycle_status: 'active', coding_agent: 'claude' },
    ]);
  });
});
