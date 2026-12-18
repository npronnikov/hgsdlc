package ru.hgd.sdlc.application.settings.port.out;

/** Catalog authoring's narrow runtime settings view. */
public interface CatalogRuntimeSettingsReader {
    String DEFAULT_LOCAL_GIT_USERNAME = "hgsdlc";
    String DEFAULT_LOCAL_GIT_EMAIL = "hgsdlc@sdlc.com";

    View getRuntimeSettings();

    interface View {
        String catalogRepoUrl();
        String catalogDefaultBranch();
        String localGitUsername();
        String localGitEmail();
    }
}
