/**
 * SubagentEditorPage — тонкий композитор редактора сабагента.
 * Состояние и логика — в useSubagentEditor; здесь — только композиция секций:
 *   - HeaderActionsPortal (SubagentPublicationActions);
 *   - split-layout: editor-panel (SubagentContentEditor) + side-panel (SubagentBasicFields).
 *
 * Порт дословный из frontend/src/pages/SubagentEditor.jsx (структура + className).
 */

import { useParams, useLocation } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { StatusTag, ErrorSummary } from '@shared/index';
import { useSubagentEditor } from '../hooks/useSubagentEditor';
import { SubagentBasicFields } from './SubagentBasicFields';
import { SubagentContentEditor } from './SubagentContentEditor';
import { SubagentVersionDropdown } from './SubagentVersionDropdown';
import { SubagentPublicationActions } from './SubagentPublicationActions';

export function SubagentEditorPage(): JSX.Element {
  const params = useParams();
  const location = useLocation();
  const { t } = useTranslation();
  const isCreateRoute = location.pathname.endsWith('/subagents/create');
  const subagentIdParam = params.subagentId;

  const editor = useSubagentEditor({ subagentIdParam, isCreateRoute });

  const showVersionDropdown = !editor.isNewSubagent && editor.versionSelectOptions.length > 0;
  const versionSelectNode = (
    <SubagentVersionDropdown
      value={editor.subagentVersion}
      versionOptions={editor.versionOptions}
      disabled={editor.isEditing}
      onChange={(value) => {
        void editor.loadVersion(value);
      }}
    />
  );

  const statusNode = (
    <StatusTag value={editor.publicationStatus || (editor.currentStatus === 'published' ? 'published' : 'draft')} />
  );

  return (
    <div className="editor-page rule-editor-page">
      <HeaderActionsPortal>
        <SubagentPublicationActions
          publishedPrUrl={editor.publishedPrUrl}
          canManageCatalog={editor.canManageCatalog}
          isEditing={editor.isEditing}
          currentStatus={editor.currentStatus}
          canEditCurrentDraft={editor.canEditCurrentDraft}
          canWithdrawPublication={editor.canWithdrawPublication}
          onWithdrawPublication={() => {
            void editor.withdrawPublication();
          }}
          scope={editor.scope}
          saving={editor.saving}
          nextDraftVersion={editor.nextDraftVersion}
          onCreateNewVersion={editor.startDraftFromPublished}
          onBeginEdit={editor.beginEditDraft}
          onPublishTeam={async () => {
            const ok = await editor.save({ publish: true });
            if (ok) {
              /* isEditing переключится внутри save */
            }
          }}
          onOpenPublishDialog={editor.openPublishDialog}
          onCancel={() => {
            if (editor.isNewSubagent) {
              editor.startCreate();
            } else if (editor.selectedSubagentId) {
              void editor.reloadCurrent();
            }
          }}
          onSave={() => {
            void editor.save();
          }}
          publishDialogOpen={editor.publishDialogOpen}
          publishVariant={editor.publishVariant}
          publishVersion={editor.publishVersion}
          releaseVersion={editor.releaseVersion}
          onClosePublishDialog={editor.closePublishDialog}
          onConfirmPublish={() => {
            void editor.save({ publish: true, release: editor.publishVariant === 'major' });
          }}
          onPublishVariantChange={editor.setPublishVariant}
        />
      </HeaderActionsPortal>

      <div className="split-layout rule-editor-layout subagent-editor-layout">
        <SubagentContentEditor
          isEditing={editor.isEditing}
          codingAgent={editor.codingAgent}
          subagentId={editor.subagentId}
          definitionContent={editor.definitionContent}
          onDefinitionContentChange={editor.setDefinitionContent}
        />
        <div className="side-panel">
          {editor.saveFeedback.hasErrors && (
            <ErrorSummary
              error={editor.saveFeedback.summaryError}
              fallback={t('catalog.failedSave')}
            />
          )}
          <SubagentBasicFields
            isReadOnly={editor.isReadOnly}
            isCreateRoute={isCreateRoute}
            isNewSubagent={!showVersionDropdown}
            selectedSubagentId={editor.selectedSubagentId}
            name={editor.name}
            description={editor.description}
            subagentId={editor.subagentId}
            codingAgent={editor.codingAgent}
            teamCode={editor.teamCode}
            scope={editor.scope}
            tags={editor.tags}
            tagOptions={editor.tagOptions}
            onNameChange={editor.setName}
            onDescriptionChange={editor.setDescription}
            onSubagentIdChange={editor.setSubagentId}
            onCodingAgentChange={editor.applyAgentTemplate}
            onTeamCodeChange={editor.setTeamCode}
            onScopeChange={editor.setScope}
            onTagsChange={editor.setTags}
            versionSelectNode={versionSelectNode}
            statusNode={statusNode}
            fieldErrors={editor.saveFeedback.fieldErrors}
          />
        </div>
      </div>
    </div>
  );
}
