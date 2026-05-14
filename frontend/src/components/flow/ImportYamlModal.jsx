import { useRef, useState } from 'react';
import { Button, message, Modal, Typography } from 'antd';
import { UploadOutlined } from '@ant-design/icons';
import Editor from '@monaco-editor/react';
import { configureMonacoThemes } from '../../utils/monacoTheme.js';

const { Text } = Typography;

const YAML_EDITOR_OPTIONS = {
  minimap: { enabled: false },
  scrollBeyondLastLine: false,
  automaticLayout: true,
  wordWrap: 'on',
  fontFamily: "'Monaco', 'Menlo', 'Ubuntu Mono', 'Consolas', 'source-code-pro', monospace",
  fontSize: 13,
  lineHeight: 20,
  tabSize: 2,
  insertSpaces: true,
};

export function ImportYamlModal({ open, onClose, onImport, monacoTheme }) {
  const [yamlText, setYamlText] = useState('');
  const fileInputRef = useRef(null);

  const handleConfirm = () => {
    if (!yamlText.trim()) {
      return;
    }
    const ok = onImport(yamlText);
    if (ok) {
      setYamlText('');
      onClose();
    }
  };

  const handleCancel = () => {
    setYamlText('');
    onClose();
  };

  const handleFile = (event) => {
    const file = event.target.files?.[0];
    if (!file) {
      return;
    }
    const reader = new FileReader();
    reader.onload = (e) => {
      const text = e.target?.result;
      if (typeof text === 'string') {
        setYamlText(text);
      }
    };
    reader.onerror = () => {
      message.error('Failed to read file');
    };
    reader.readAsText(file);
    event.target.value = '';
  };

  return (
    <Modal
      title="Import flow from YAML"
      open={open}
      onCancel={handleCancel}
      onOk={handleConfirm}
      okText="Import"
      cancelText="Cancel"
      okButtonProps={{ disabled: !yamlText.trim() }}
      width={720}
    >
      <div className="import-yaml-modal-content">
        <Text type="secondary">
          Paste YAML content or upload a .yaml file. This will replace the current nodes and flow metadata.
        </Text>
        <div>
          <input
            ref={fileInputRef}
            type="file"
            accept=".yaml,.yml"
            onChange={handleFile}
            style={{ display: 'none' }}
          />
          <Button
            icon={<UploadOutlined />}
            onClick={() => fileInputRef.current?.click()}
          >
            Upload .yaml file
          </Button>
        </div>
        <div className="import-yaml-editor-wrap">
          <Editor
            height="420px"
            language="yaml"
            beforeMount={configureMonacoThemes}
            theme={monacoTheme}
            value={yamlText}
            onChange={(value) => setYamlText(value ?? '')}
            options={YAML_EDITOR_OPTIONS}
          />
        </div>
      </div>
    </Modal>
  );
}
