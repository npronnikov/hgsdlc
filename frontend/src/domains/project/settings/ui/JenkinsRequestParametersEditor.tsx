import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Input, Select, Typography } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { parameterRowsError, readJenkinsParameters, updateJenkinsParameter, writeJenkinsParameters,
  type JenkinsParameterRow } from '../lib/jenkinsRequestParameters';

const RUN_PATHS = ['run.id', 'run.flow', 'run.target_branch', 'run.feature_request', 'run.created_by'];
type Row = JenkinsParameterRow & { key: number };

export function JenkinsRequestParametersEditor({ value, onChange, onValidityChange }: {
  value: string;
  onChange: (yaml: string) => void;
  onValidityChange: (invalid: boolean) => void;
}): JSX.Element {
  const { t } = useTranslation();
  const [rows, setRows] = useState<Row[]>([]);
  const [invalidYaml, setInvalidYaml] = useState(false);
  const sequence = useRef(0);
  const lastWritten = useRef<string>();

  useEffect(() => {
    if (value === lastWritten.current) return;
    try {
      setRows(readJenkinsParameters(value).map(row => ({ ...row, key: ++sequence.current })));
      setInvalidYaml(false);
    } catch { setInvalidYaml(true); }
  }, [value]);

  const change = (next: Row[]) => {
    setRows(next);
    // Incomplete or duplicate names stay local until corrected; never collapse YAML map keys.
    if (parameterRowsError(next)) return;
    try {
      const yaml = writeJenkinsParameters(value, next);
      lastWritten.current = yaml;
      onChange(yaml);
    } catch { setInvalidYaml(true); }
  };
  const error = parameterRowsError(rows);
  useEffect(() => { onValidityChange(invalidYaml || Boolean(error)); }, [invalidYaml, error, onValidityChange]);

  return <section data-testid="jenkins-request-parameters" style={{ marginBottom: 20 }}>
    <Typography.Title level={5}>{t('projectSettings.requestParametersTitle')}</Typography.Title>
    {invalidYaml && <Alert type="warning" showIcon message={t('projectSettings.requestParametersYamlError')} />}
    {error && <Alert type="error" showIcon message={t(`projectSettings.requestParametersError_${error}`)} />}
    <table style={{ width: '100%', tableLayout: 'fixed', borderSpacing: '8px 10px' }}>
      <thead><tr>
        <th style={{ width: '23%', textAlign: 'left' }}>{t('projectSettings.requestParameterName')}</th>
        <th style={{ textAlign: 'left' }}>{t('projectSettings.requestParameterValue')}</th>
        <th style={{ width: 100, textAlign: 'left' }}>{t('projectSettings.requestParameterIn')}</th>
        <th style={{ width: 32 }} />
      </tr></thead>
      <tbody>{rows.map((row, index) => <tr key={row.key} style={{ verticalAlign: 'top' }}>
        <td><Input aria-label={`${t('projectSettings.requestParameterName')} ${index + 1}`}
          disabled={invalidYaml} value={row.name} maxLength={128}
          onChange={event => change(rows.map(item => item.key === row.key
            ? { ...updateJenkinsParameter(item, 'name', event.target.value), key: item.key } : item))} /></td>
        <td><Input.TextArea aria-label={`${t('projectSettings.requestParameterValue')} ${index + 1}`}
          disabled={invalidYaml} value={row.value} autoSize={{ minRows: 1, maxRows: 5 }}
          onChange={event => change(rows.map(item => item.key === row.key
            ? { ...updateJenkinsParameter(item, 'value', event.target.value), key: item.key } : item))} />
          <details style={{ marginTop: 8, fontSize: 12 }}>
            <summary style={{ cursor: 'pointer' }}>{t('projectSettings.templateVariables')}</summary>
            <div style={{ display: 'grid', gap: 8, marginTop: 8, color: 'var(--text-muted)' }}>
              <div><strong>run:</strong>{' '}{RUN_PATHS.map(path => <code key={path}
                style={{ display: 'inline-block', marginRight: 6 }}>{'${' + path + '}'}</code>)}</div>
              <div><strong>env:</strong>{' '}<code>{'${env.NAME}'}</code>, <code>{'${env["KEY"]}'}</code></div>
              <div>{t('projectSettings.requestParameterVariablesHelp')}</div>
            </div>
          </details>
        </td>
        <td><Select aria-label={`${t('projectSettings.requestParameterIn')} ${index + 1}`} style={{ width: '100%' }}
          disabled={invalidYaml} value={row.in} options={['body', 'header', 'query'].map(location => ({ value: location, label: location }))}
          onChange={location => change(rows.map(item => item.key === row.key
            ? { ...updateJenkinsParameter(item, 'in', location), key: item.key } : item))} /></td>
        <td><Button icon={<DeleteOutlined />} aria-label={`${t('common.delete')} ${index + 1}`}
          disabled={invalidYaml} onClick={() => change(rows.filter(item => item.key !== row.key))} /></td>
      </tr>)}</tbody>
    </table>
    <Button icon={<PlusOutlined />} disabled={invalidYaml || rows.length >= 100}
      onClick={() => change([...rows, { key: ++sequence.current, origin: 'request', name: '', value: '', in: 'body' }])}>
      {t('projectSettings.requestParameterAdd')}
    </Button>
  </section>;
}
