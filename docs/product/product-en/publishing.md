---
key: publishing
title: Building and GitVerse Pages
group: For developers
order: 98
status: active
last_updated: 2026-09-28
---

# Building and publishing the handbook

## Updating content

To correct text on the website, update the corresponding Markdown files in `docs/product/product-ru/` (Russian) and `docs/product/product-en/` (English), then rebuild the HTML. Do not edit the generated file manually: the next build will overwrite those changes. The [feature documentation guidelines](capabilities/README.md) are intended for documentation authors.

From the repository root, using Node.js 22 from `.nvmrc`:

```bash
npm --prefix docs/product ci
npm --prefix docs/product run build
```

The result is **`docs/index.html`**. If dependencies are installed, running `npm --prefix docs/product run build` from the root is enough.

The generator dependencies are declared in `docs/product/package.json` and locked in `docs/product/package-lock.json`. Building the handbook does not require installing frontend dependencies.

Page template: `docs/product/scripts/product-docs.template.html`. Generator: `docs/product/scripts/build-product-docs.mjs`. It checks that local link targets exist, keys and IDs are unique, and links between embedded sections are valid, and preserves multiline HTML formatting.

Feature descriptions, styles, and navigation are embedded in the HTML. Links between product documents become navigation within the handbook. Technical materials outside it and “Source” links lead to files on the `master` branch in GitVerse; their contents may change independently of the published revision. Network access is required to use them.

## Two languages

A single `docs/index.html` file contains every section in Russian and English. The **RU / EN** switch keeps the current document and subsection. The browser remembers your choice when local storage is available. On a first visit without a direct link, an English-language browser selects English; other browsers select Russian.

Direct links specify the language regardless of the saved preference: `#doc/getting-started` opens the Russian section, and `#en/doc/getting-started` opens the English section. Search uses the selected language, and printing includes only that language. External technical guides retain their original language.

When adding or changing a document, update both versions. Keep `key`, `id`, `domain`, `order`, `status`, `last_updated`, and the order and levels of headings identical. Translate `title`, `group`, body text, and link labels. Relative paths between product documents stay the same; link fragments must match headings in the target language. The generator checks translation coverage, metadata, heading structure, and internal links.

From the repository root, verify the build, navigation, and language switching:

```bash
npm --prefix docs/product test
```

## GitVerse Pages: publishing from a branch

For the current structure, use the **“Branch”** source and the **`/docs`** folder. GitVerse publishes the selected folder's contents; `index.html` takes priority over `index.md` and `README.md`. According to the [GitVerse quick start](https://gitverse.ru/docs/pages/quick-start/), the repository must be public and CI/CD must be enabled.

1. Rebuild the handbook and include `docs/index.html` together with changed source files in a commit on the selected branch.
2. In the repository, open **Settings → Pages** and enable Pages.
3. Select **Branch**, specify the branch with the prepared files, and select the **`/docs`** folder.
4. Save the settings and check the publication log.

This mode uses the built-in [Jekyll build](https://gitverse.ru/docs/pages/docs/from-branch/) and runs on commits to the selected branch. It does not run our generator's npm command by itself: update the ready-made HTML before committing.

Project address: [kakvsbere.gitverse.site/hgsdlc](https://kakvsbere.gitverse.site/hgsdlc). After publication, open the site and check that your revision appears.

## When a workflow is needed

If HTML should be built during publication, use the **“Workflow”** source. In `.gitverse/workflows`, configure Node.js installation, `npm --prefix docs/product ci`, and `npm --prefix docs/product run build` from the repository root. The official `gitverse/upload-pages-artifact@v1.0.0` then receives the site directory through `path`, and `gitverse/deploy-pages@v1.0.0` publishes the artifact. The directory root must contain `index.html`.

Choose the publication directory explicitly: you can prepare a separate folder containing HTML and the required resources. You do not have to upload the entire `docs` folder with its technical materials. An example and requirements are provided in the [official workflow guide](https://gitverse.ru/docs/pages/docs/from-workflow).

## Checks before publication

Open `docs/index.html` and check search, the menu, the mobile layout, and links. After publication, repeat the checks at the project address, including the RU / EN switch and the direct links `#doc/getting-started` and `#en/doc/getting-started`. Make sure the expected revision date is visible on the site. If the page is outdated, check the selected branch, the presence of updated HTML, and the Pages build log.
