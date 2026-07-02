import { apiRequest } from './request.js';

export const listTeams = () =>
  apiRequest('/teams');

export const listAdminTeams = () =>
  apiRequest('/admin/teams');

export const createTeam = (payload) =>
  apiRequest('/admin/teams', {
    method: 'POST',
    body: JSON.stringify(payload),
  });

export const updateTeam = (teamId, payload) =>
  apiRequest(`/admin/teams/${teamId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
