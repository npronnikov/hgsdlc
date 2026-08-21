import { afterEach, describe, expect, it } from 'vitest';
import {
  DRAFT_PREFIX,
  readDraft,
  removeDraft,
  setChatNoneContext,
  threadKey,
  writeDraft,
} from './assistantThreadStore';

afterEach(() => {
  setChatNoneContext(null);
  sessionStorage.clear();
});

describe('threadKey', () => {
  it('returns the bare conversationId for an existing chat', () => {
    expect(threadKey('chat', null, 'c1')).toBe('c1');
  });

  it('namespaces the empty panel by the window context', () => {
    setChatNoneContext('run:r1');
    expect(threadKey('chat', null, null)).toBe('chat:none@run:r1');
  });

  it('falls back to a shared key without a context', () => {
    expect(threadKey('chat', null, null)).toBe('chat:none@global');
  });

  it('keeps the gate branch context-free', () => {
    setChatNoneContext('run:r1');
    expect(threadKey('gate', 'g1', null)).toBe('gate:g1');
    expect(threadKey('gate', null, null)).toBe('gate:__none__');
  });
});

describe('empty-panel draft', () => {
  it('does not leak from one screen context into another', () => {
    setChatNoneContext('run:r1');
    writeDraft(threadKey('chat', null, null), 'question about run A');

    setChatNoneContext('flow-editor:f-1');
    expect(readDraft(threadKey('chat', null, null))).toBeNull();

    setChatNoneContext('run:r1');
    expect(readDraft(threadKey('chat', null, null))).toBe('question about run A');
    expect(sessionStorage.getItem(`${DRAFT_PREFIX}chat:none@run:r1`)).toBe('question about run A');
  });

  it('removeDraft evicts the namespaced key', () => {
    setChatNoneContext('run:r1');
    const key = threadKey('chat', null, null);
    writeDraft(key, 'draft');
    removeDraft(key);
    expect(readDraft(key)).toBeNull();
  });
});
