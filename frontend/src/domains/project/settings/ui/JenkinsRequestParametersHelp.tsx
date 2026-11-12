import { useTranslation } from 'react-i18next';

const RUN_PATHS = ['run.id', 'run.flow', 'run.target_branch', 'run.feature_request', 'run.created_by'];
const YAML_EXAMPLE = [
  'request:',
  '  parameters:',
  '    - name: param1',
  '      value: \'${env["KEY"]!"text value"}\'',
  '      in: body',
  '    - name: X-Run-Id',
  '      value: \'${run.id}\'',
  '      in: header',
  '    - name: label',
  '      value: \'build-${run.id}\'',
  '      in: query',
].join('\n');

export function JenkinsRequestParametersHelp(): JSX.Element {
  const { t } = useTranslation();

  return <div data-testid="jenkins-request-parameters-help" style={{ marginTop: 8 }}>
    <details>
      <summary style={{ cursor: 'pointer' }}>{t('projectSettings.requestParametersHelpTitle')}</summary>
      <p style={{ marginTop: 8 }}>{t('projectSettings.requestParametersYamlHelp')}</p>
      <pre className="mono" style={{ overflowX: 'auto', margin: '8px 0' }}><code>{YAML_EXAMPLE}</code></pre>
      <div style={{ display: 'grid', gap: 8, marginTop: 8 }}>
        <div><strong>run:</strong>{' '}{RUN_PATHS.map(path => <code key={path}
          style={{ display: 'inline-block', marginRight: 6 }}>{'${' + path + '}'}</code>)}</div>
        <div><strong>env:</strong>{' '}<code>{'${env.NAME}'}</code>, <code>{'${env["KEY"]}'}</code></div>
        <div>{t('projectSettings.requestParameterVariablesHelp')}</div>
      </div>
    </details>
  </div>;
}
