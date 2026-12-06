import { describe, expect, it } from 'vitest';
import { applyStreamEvent, buildQuestionAnswers, EMPTY_TURN } from './liveTurn';
import { chatBucket, filterChats, groupChatsByDay } from './chatGroups';
import { classifyDiff } from './diffLines';
import { chatDisplayTitle } from './prompts';
import type { RepoChat } from './types';

const NOW = new Date(2026, 11, 5, 15, 0, 0);

function at(daysAgo: number, hour = 10): string {
  return new Date(2026, 11, 5 - daysAgo, hour, 0, 0).toISOString();
}

function chat(id: string, updatedAt: string | null): RepoChat {
  return {
    id, project_id: 'p', repository_alias: 'main', base_branch: 'main', base_head_sha: null,
    status: 'ready', error_message: null, title: id, created_at: null, updated_at: updatedAt, turn_active: false, awaiting_answer: false,
  };
}

describe('repo chat model', () => {
  it('assembles a live turn from stream events', () => {
    let turn = EMPTY_TURN;
    turn = applyStreamEvent(turn, { type: 'tool_call', id: 't1', title: 'Read a.ts', status: 'in_progress' });
    turn = applyStreamEvent(turn, { type: 'message', text: 'Hel' });
    turn = applyStreamEvent(turn, { type: 'ping' });
    turn = applyStreamEvent(turn, { type: 'message', text: 'lo' });
    turn = applyStreamEvent(turn, { type: 'tool_call_update', id: 't1', status: 'completed' });
    expect(turn.text).toBe('Hello');
    expect(turn.toolCalls).toEqual([{ id: 't1', title: 'Read a.ts', kind: null, status: 'completed' }]);
    expect(turn.finished).toBe(false);
    expect(applyStreamEvent(turn, { type: 'done', stop_reason: 'end_turn' }).finished).toBe(true);
    const failed = applyStreamEvent(turn, { type: 'error', code: 'REPO_CHAT_BUSY', message: 'busy' });
    expect(failed.error).toEqual({ code: 'REPO_CHAT_BUSY', message: 'busy' });
  });

  it('groups chats by last activity day and drops empty groups', () => {
    expect(chatBucket(at(1, 23), NOW)).toBe('yesterday');
    expect(chatBucket('bad', NOW)).toBe('earlier');
    const groups = groupChatsByDay([chat('old', at(30)), chat('now', at(0)), chat('mid', at(3))], NOW);
    expect(groups.map((group) => [group.bucket, group.chats.map((item) => item.id)])).toEqual([
      ['today', ['now']],
      ['week', ['mid']],
      ['earlier', ['old']],
    ]);
  });

  it('classifies unified diff lines', () => {
    const lines = classifyDiff('diff --git a/x b/x\n--- a/x\n+++ b/x\n@@ -1 +1 @@\n-old\n+new\n same\n');
    expect(lines.map((line) => line.kind)).toEqual(['meta', 'meta', 'meta', 'hunk', 'remove', 'add', 'context']);
  });

  it('titles a chat by its first non-empty line', () => {
    expect(chatDisplayTitle('\n  Fix login \nmore', 'x')).toBe('Fix login');
    expect(chatDisplayTitle(null, 'Untitled')).toBe('Untitled');
  });

  it('tracks a pending agent question until it is answered', () => {
    const questions = [{ header: 'Тесты', question: 'Где?', multi_select: false, options: [{ label: 'tests/', description: null }] }];
    let turn = applyStreamEvent(EMPTY_TURN, { type: 'question', question_id: 'q1', questions });
    expect(turn.question).toEqual({ id: 'q1', questions });
    expect(applyStreamEvent(turn, { type: 'question_answered', question_id: 'other' }).question).not.toBeNull();
    turn = applyStreamEvent(turn, { type: 'question_answered', question_id: 'q1', status: 'answered' });
    expect(turn.question).toBeNull();
  });

  it('builds agent answers by question index', () => {
    const questions = [
      { header: null, question: 'a', multi_select: false, options: [] },
      { header: null, question: 'b', multi_select: true, options: [] },
      { header: null, question: 'c', multi_select: false, options: [] },
    ];
    expect(buildQuestionAnswers(questions, { 0: ['tests/'], 1: ['x', 'y'] }, { 1: ' своё ', 2: '  ' }))
      .toEqual({ 0: 'tests/', 1: 'x, y, своё' });
  });

  it('keeps chats whose messages matched the search', () => {
    const chats = [chat('a', null), chat('b', null)];
    expect(filterChats(chats, 'zzz', {}, 'Untitled')).toEqual([]);
    expect(filterChats(chats, 'zzz', {}, 'Untitled', new Set(['b'])).map((c) => c.id)).toEqual(['b']);
  });
});
