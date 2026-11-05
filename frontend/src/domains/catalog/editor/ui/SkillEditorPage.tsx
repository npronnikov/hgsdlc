/**
 * SkillEditorPage — тонкий композитор редактора скилла.
 * Состояние и логика — в useSkillEditor; здесь — только композиция секций:
 *   - HeaderActionsPortal (publish/edit/delete-draft через SkillPublicationActions);
 *   - split-layout: editor-panel (SkillContentEditor) + side-panel, в котором
 *     Files-панель (SkillFilesPanel) лежит НАД SkillBasicFields — как в v1.
 *
 * Порт из frontend/src/pages/SkillEditor.jsx (структура + className).
 */

import { useParams, useLocation } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { StatusTag, ErrorSummary } from '@shared/index';
import { useSkillEditor } from '../hooks/useSkillEditor';
import { SkillBasicFields } from './SkillBasicFields';
import { SkillContentEditor } from './SkillContentEditor';
import { SkillFilesPanel } from './SkillFilesPanel';
import { SkillVersionDropdown } from './SkillVersionDropdown';
import { SkillPublicationActions } from './SkillPublicationActions';

export function SkillEditorPage(): JSX.Element {
  const params = useParams();
  const location = useLocation();
  const { t } = useTranslation();
  const isCreateRoute = location.pathname.endsWith('/skills/create');
  const skillIdParam = params.skillId;

  const editor = useSkillEditor({ skillIdParam, isCreateRoute });

  const versionSelectNode = (
    <SkillVersionDropdown
      value={editor.skillVersion}
      versionOptions={editor.versionOptions}
      disabled={editor.isEditing}
      onChange={(value) => {
        void editor.handleVersionSelect(value);
      }}
    />
  );

  const statusNode = (
    <StatusTag value={editor.publicationStatus || (editor.currentStatus === 'published' ? 'published' : 'draft')} />
  );

  return (
    <div className="rule-editor-page">
      <HeaderActionsPortal>
        <SkillPublicationActions
          canManageCatalog={editor.canManageCatalog}
          isEditing={editor.isEditing}
          currentStatus={editor.currentStatus}
          canEditCurrentDraft={editor.canEditCurrentDraft}
          canDeleteDraft={editor.canDeleteDraft}
          canWithdrawPublication={editor.canWithdrawPublication}
          onWithdrawPublication={() => {
            void editor.withdrawPublication();
          }}
          scope={editor.scope}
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
          onDeleteDraft={() => {
            void editor.deleteDraft();
          }}
          onSave={() => {
            void editor.save({ publish: false });
          }}
          publishDialogOpen={editor.publishDialogOpen}
          publishVariant={editor.publishVariant}
          publishLabel={editor.publishLabel}
          releaseLabel={editor.releaseLabel}
          onClosePublishDialog={editor.closePublishDialog}
          onConfirmPublish={() => {
            void editor.confirmPublish();
          }}
          onPublishVariantChange={editor.setPublishVariant}
        />
      </HeaderActionsPortal>

      <div className="split-layout rule-editor-layout">
        <SkillContentEditor
          isEditing={editor.isEditing}
          editorValue={editor.editorValue}
          selectedFilePath={editor.selectedFilePath}
          onEditorValueChange={editor.setEditorValue}
        />
        <div className="side-panel skill-side-stack">
          {editor.saveFeedback.hasErrors && (
            <ErrorSummary
              error={editor.saveFeedback.summaryError}
              fallback={t('catalog.failedSave')}
            />
          )}
          <SkillFilesPanel
            isEditing={editor.isEditing}
            packageFiles={editor.packageFiles}
            folderPaths={editor.folderPaths}
            selectedTreeKey={editor.selectedTreeKey}
            onSelectFile={editor.handleSelectFile}
            onSelectedTreeKeyChange={editor.setSelectedTreeKey}
            onCreateFolderClick={() => editor.openCreateFolderDialog()}
            onCreateFileClick={() => editor.openCreateFileDialog()}
            onRemoveSelectedNode={editor.removeSelectedNode}
            createFolderModalOpen={editor.createFolderModalOpen}
            newFolderPath={editor.newFolderPath}
            onNewFolderPathChange={editor.setNewFolderPath}
            onCancelCreateFolder={editor.cancelCreateFolder}
            onConfirmCreateFolder={editor.confirmCreateFolder}
            createFileModalOpen={editor.createFileModalOpen}
            newFilePath={editor.newFilePath}
            onNewFilePathChange={editor.setNewFilePath}
            onCancelCreateFile={editor.cancelCreateFile}
            onConfirmCreateFile={editor.confirmCreateFile}
          />
          <SkillBasicFields
            isEditing={editor.isEditing}
            isCreateRoute={isCreateRoute}
            selectedSkillId={editor.selectedSkillId}
            name={editor.name}
            description={editor.description}
            skillId={editor.skillId}
            codingAgent={editor.codingAgent}
            teamCode={editor.teamCode}
            scope={editor.scope}
            platformCode={editor.platformCode}
            tags={editor.tags}
            tagOptions={editor.tagOptions}
            skillKind={editor.skillKind}
            onNameChange={editor.setName}
            onDescriptionChange={editor.setDescription}
            onSkillIdChange={editor.setSkillId}
            onCodingAgentChange={(v) => {
              void editor.setCodingAgentWithConfirm(v);
            }}
            onTeamCodeChange={editor.setTeamCode}
            onScopeChange={editor.setScope}
            onPlatformCodeChange={editor.setPlatformCode}
            onTagsChange={editor.setTags}
            onSkillKindChange={editor.setSkillKind}
            versionSelectNode={versionSelectNode}
            statusNode={statusNode}
            fieldErrors={editor.saveFeedback.fieldErrors}
          />
        </div>
      </div>
    </div>
  );
}
