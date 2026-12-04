let loading;

function loadMonaco() {
  loading ??= new Promise((resolve, reject) => {
    const script = document.createElement("script");
    script.src = "/monaco/vs/loader.js";
    script.onerror = () => reject(new Error("Не удалось загрузить Monaco Editor"));
    script.onload = () => {
      const amd = globalThis.require;
      amd.config({paths: {vs: "/monaco/vs"}});
      amd(["vs/editor/editor.main"], monaco => {
        if (monaco.languages.getLanguages().some(language => language.id === "yaml")) resolve(monaco);
        else amd(["vs/basic-languages/monaco.contribution"], () => resolve(monaco), reject);
      }, reject);
    };
    document.head.append(script);
  });
  return loading;
}

export async function createEditor(host, label, options, save) {
  const monaco = await loadMonaco();
  const editor = monaco.editor.create(host, {
    ariaLabel: label,
    automaticLayout: true,
    fontSize: 13,
    minimap: {enabled: false},
    scrollBeyondLastLine: false,
    scrollbar: {alwaysConsumeMouseWheel: false},
    tabSize: 2,
    ...options,
  });
  editor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.KeyS, save);
  return {editor, monaco};
}
