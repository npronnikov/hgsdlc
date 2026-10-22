/**
 * launchProfileForm — применение выбранной из поиска конфигурации запуска в
 * форму консоли. Выбор в поиске — явное действие пользователя, поэтому
 * конфигурация подставляет ВСЕ свои поля поверх текущих значений. Задача
 * (описание и приложенные файлы) — не часть конфигурации и не затрагивается.
 */

import type { FormInstance } from 'antd';

import type { ProjectLaunchProfile } from '../api/launchProfilesApi';

/** Какие поля формы заполнила конфигурация — для тоста «применено». */
export function applyLaunchProfileToForm(
  form: FormInstance,
  profile: ProjectLaunchProfile,
): string[] {
  const patch: Record<string, unknown> = {
    publish_mode: profile.publish_mode,
    gate_mode: profile.gate_mode,
    external_gate_bindings: { ...(profile.external_gate_bindings ?? {}) },
  };
  if (profile.flow_repository_alias) {
    patch.flow_repository_alias = profile.flow_repository_alias;
  }
  form.setFieldsValue(patch);
  return Object.keys(patch);
}
