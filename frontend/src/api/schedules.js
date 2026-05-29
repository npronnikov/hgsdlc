import { apiRequest } from './request.js';

export const listSchedules = (projectId) =>
  apiRequest(`/run-schedules${projectId ? `?projectId=${encodeURIComponent(projectId)}` : ''}`);

export const createSchedule = (payload) =>
  apiRequest('/run-schedules', {
    method: 'POST',
    body: JSON.stringify(payload),
  });

export const updateSchedule = (id, payload) =>
  apiRequest(`/run-schedules/${id}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });

export const pauseSchedule = (id) =>
  apiRequest(`/run-schedules/${id}/pause`, {
    method: 'POST',
  });

export const resumeSchedule = (id) =>
  apiRequest(`/run-schedules/${id}/resume`, {
    method: 'POST',
  });

export const triggerSchedule = (id) =>
  apiRequest(`/run-schedules/${id}/trigger`, {
    method: 'POST',
  });

export const deleteSchedule = (id) =>
  apiRequest(`/run-schedules/${id}`, {
    method: 'DELETE',
  });
