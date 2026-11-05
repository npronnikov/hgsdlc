import { act, renderHook } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { ApiRequestError } from '@shared/api/request';
import { errorTexts } from './errorText';
import { useServerFeedback } from './useServerFeedback';

const nameViolation = {
  code: 'required', location: 'body', path: '/name', message: 'name is required',
};
const descriptionViolation = {
  code: 'max_length', location: 'body', path: '/description', message: 'description is too long',
  params: { max: 1024, unit: 'characters' },
};
const error = () => new ApiRequestError('validation_error: name is required', 'validation_error',
  [nameViolation.message, descriptionViolation.message], 400, [nameViolation, descriptionViolation]);

describe('useServerFeedback lifecycle', () => {
  it('removes corrected violations and their real backend legacy projections', () => {
    const { result } = renderHook(() => useServerFeedback());
    act(() => result.current.record(error()));
    act(() => result.current.onFieldEdit('name'));
    expect(result.current.fieldErrors).toEqual({ description: ['Description: maximum 1024 characters'] });
    expect(errorTexts(result.current.summaryError).lines).toEqual(['Description: maximum 1024 characters']);
    act(() => result.current.onFieldEdit('description'));
    expect(result.current.summaryError).toBeNull();
    expect(result.current.hasErrors).toBe(false);
  });

  it('keeps independent legacy errors when the last field violation is dismissed', () => {
    const { result } = renderHook(() => useServerFeedback());
    act(() => result.current.record(new ApiRequestError('validation_error: name is required', 'validation_error',
      [nameViolation.message, 'Publication is locked'], 400, [nameViolation])));
    act(() => result.current.onFieldEdit('name'));
    expect(errorTexts(result.current.summaryError).lines).toEqual(['Publication is locked']);
  });

  it('dismisses the old wording of a one-to-one legacy projection too', () => {
    const { result } = renderHook(() => useServerFeedback());
    act(() => result.current.record(new ApiRequestError('validation_error: Display name is too long', 'validation_error',
      ['Display name must be at most 255 characters'], 400, [{ code: 'max_length', location: 'body',
        path: '/display_name', message: 'display_name must be at most 255 characters', params: { max: 255 } }])));
    act(() => result.current.onFieldEdit('display_name'));
    expect(result.current.summaryError).toBeNull();
  });

  it.each(['edit', 'clear', 'new attempt'] as const)('ignores pending failures after %s', (action) => {
    const { result } = renderHook(() => useServerFeedback());
    let token = 0;
    act(() => { token = result.current.begin(); });
    act(() => {
      if (action === 'edit') result.current.onFieldEdit('name');
      else if (action === 'clear') result.current.clear();
      else result.current.begin();
    });
    act(() => result.current.fail(token, error()));
    expect(result.current.summaryError).toBeNull();
    expect(result.current.fieldErrors).toEqual({});
  });

  it('accepts the next submission after an edit', () => {
    const { result } = renderHook(() => useServerFeedback());
    act(() => result.current.onFieldEdit('name'));
    let token = 0;
    act(() => { token = result.current.begin(); });
    act(() => result.current.fail(token, error()));
    expect(result.current.fieldErrors.name).toEqual(['Name: is required']);
  });
});
