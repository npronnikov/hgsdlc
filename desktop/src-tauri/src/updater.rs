use std::time::Duration;
use tauri::{menu::MenuItem, AppHandle, Manager, Wry};
use tauri_plugin_dialog::{DialogExt, MessageDialogButtons};
use tauri_plugin_updater::{Updater, UpdaterExt};
use tokio::sync::Mutex;

const INTERVAL: Duration = Duration::from_secs(6 * 60 * 60);
const CHECK: &str = "Проверить обновления…";
const RELEASES: &str = "https://github.com/remygin/hgsdlc-desktop-releases/releases/download";

struct Checks {
    item: MenuItem<Wry>,
    // The lock covers the entire check, download, prompt and installation.
    deferred: Mutex<Option<String>>,
}

pub fn start(app: &AppHandle, item: MenuItem<Wry>) {
    app.manage(Checks {
        item,
        deferred: Mutex::new(None),
    });
    if cfg!(debug_assertions) {
        return;
    }
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        loop {
            check(&app, false).await;
            tokio::time::sleep(INTERVAL).await;
        }
    });
}

pub fn check_now(app: &AppHandle) {
    let app = app.clone();
    tauri::async_runtime::spawn(async move { check(&app, true).await });
}

fn message(app: &AppHandle, text: &str) {
    app.dialog()
        .message(text)
        .title("HG SDLC Desktop")
        .show(|_| {});
}

async fn check(app: &AppHandle, manual: bool) {
    let state = app.state::<Checks>();
    let Ok(mut deferred) = state.deferred.try_lock() else {
        return;
    };
    if cfg!(debug_assertions) {
        message(
            app,
            "Обновления доступны в установленной версии приложения.",
        );
        return;
    }
    #[cfg(target_os = "linux")]
    if app.env().appimage.is_none() {
        if manual {
            message(
                app,
                "Для автоматических обновлений используйте сборку AppImage.",
            );
        }
        return;
    }
    let _ = state.item.set_enabled(false);
    let _ = state.item.set_text("Проверяем обновления…");
    if let Err(reason) = run(app, &state.item, manual, &mut deferred).await {
        if manual {
            message(app, reason);
        }
        eprintln!("HG SDLC Desktop: {reason}");
    }
    let _ = state.item.set_text(CHECK);
    let _ = state.item.set_enabled(true);
}

fn expected_url(version: &str, target: &str) -> String {
    let suffix = if target.starts_with("darwin-") {
        "app.tar.gz"
    } else if target.starts_with("windows-") {
        "exe"
    } else {
        "AppImage"
    };
    format!("{RELEASES}/v{version}/HG-SDLC-Desktop-{version}-{target}.{suffix}")
}

fn build_updater<R: tauri::Runtime>(app: &AppHandle<R>) -> tauri_plugin_updater::Result<Updater> {
    app.updater_builder()
        .timeout(Duration::from_secs(20))
        .configure_client(|client| client.https_only(true))
        .version_comparator(|current, release| {
            release.version.pre.is_empty()
                && release.version.build.is_empty()
                && release.version > current
        })
        .build()
}

async fn run(
    app: &AppHandle,
    item: &MenuItem<Wry>,
    manual: bool,
    deferred: &mut Option<String>,
) -> Result<(), &'static str> {
    let updater = build_updater(app).map_err(|_| "Некорректная настройка обновлений.")?;
    let Some(mut update) = updater.check().await.map_err(|_| {
        "Не удалось проверить обновления. Проверьте доступ к GitHub и повторите попытку позже."
    })?
    else {
        if manual {
            message(app, "Установлена актуальная версия HG SDLC Desktop.");
        }
        return Ok(());
    };
    if !manual && deferred.as_ref() == Some(&update.version) {
        return Ok(());
    }
    let target = tauri_plugin_updater::target().ok_or("Эта платформа не поддерживается.")?;
    if update.download_url.as_str() != expected_url(&update.version, &target) {
        return Err("Адрес пакета обновления не соответствует версии или платформе.");
    }
    let _ = item.set_text("Загружаем обновление…");
    update.timeout = Some(Duration::from_secs(180));
    let bytes = update.download(|_, _| {}, || {}).await.map_err(|_| {
        "Не удалось загрузить пакет или проверить его подпись. Обновление отменено."
    })?;
    let _ = item.set_text("Обновление готово");
    let notes: String = update
        .body
        .as_deref()
        .unwrap_or_default()
        .chars()
        .take(600)
        .collect();
    let prompt = format!(
        "Версия {} готова к установке.\n\n{}\n\nСохраните изменения перед перезапуском приложения.",
        update.version,
        notes.trim()
    );
    let (tx, rx) = tokio::sync::oneshot::channel();
    app.dialog()
        .message(prompt)
        .title("Обновление HG SDLC Desktop")
        .buttons(MessageDialogButtons::OkCancelCustom(
            "Обновить и перезапустить".into(),
            "Позже".into(),
        ))
        .show(move |accepted| {
            let _ = tx.send(accepted);
        });
    if !rx.await.unwrap_or(false) {
        *deferred = Some(update.version);
        return Ok(());
    }
    let _ = item.set_text("Устанавливаем обновление…");
    let failure = "Не удалось установить обновление. Проверьте права на каталог приложения.";
    tauri::async_runtime::spawn_blocking(move || update.install(bytes))
        .await
        .map_err(|_| failure)?
        .map_err(|_| failure)?;
    app.request_restart();
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};
    use tauri::test::{mock_builder, mock_context, noop_assets};

    fn mock_app(version: &str) -> tauri::App<tauri::test::MockRuntime> {
        let mut ctx = mock_context(noop_assets());
        ctx.package_info_mut().version = version.parse().unwrap();
        let config: Value = serde_json::from_str(include_str!("../tauri.conf.json")).unwrap();
        let options = config["plugins"]["updater"].clone();
        assert_eq!(options["requireSignedVersion"], true);
        assert_eq!(
            options["endpoints"],
            json!([format!("{RELEASES}/latest.json")
                .replace("/download/latest.json", "/latest/download/latest.json")])
        );
        ctx.config_mut().plugins.0.insert("updater".into(), options);
        mock_builder()
            .plugin(tauri_plugin_updater::Builder::new().build())
            .build(ctx)
            .unwrap()
    }

    fn client(version: &str) -> Updater {
        build_updater(mock_app(version).handle()).unwrap()
    }

    #[test]
    fn accepts_only_newer_stable_versions_for_this_platform() {
        let client = client("0.1.3");
        let target = tauri_plugin_updater::target().unwrap();
        let manifest = |version: &str, key: &str| {
            json!({
                "version":version,
                "platforms": { (key): {"url":expected_url(version, key), "signature":"invalid"} }
            })
        };
        for v in ["0.1.2", "0.1.3", "0.2.0-beta.1", "0.2.0+meta"] {
            assert!(client
                .restore_update(manifest(v, &target))
                .unwrap()
                .is_none());
        }
        assert!(client.restore_update(manifest("0.1.4", "unknown")).is_err());
        let next = client
            .restore_update(manifest("0.1.4", &target))
            .unwrap()
            .unwrap();
        assert_eq!(next.version, "0.1.4");
        assert!(next.verify(b"invalid").is_err());
    }

    #[test]
    fn stable_asset_names_match_the_release_channel() {
        for (target, suffix) in [
            ("darwin-aarch64", "app.tar.gz"),
            ("darwin-x86_64", "app.tar.gz"),
            ("linux-x86_64", "AppImage"),
            ("windows-x86_64", "exe"),
        ] {
            assert_eq!(expected_url("1.2.3", target), format!(
                "https://github.com/remygin/hgsdlc-desktop-releases/releases/download/v1.2.3/HG-SDLC-Desktop-1.2.3-{target}.{suffix}"
            ));
        }
    }

    #[test]
    #[ignore = "requires staged release files"]
    fn verify_staged_release() {
        let dir = std::path::PathBuf::from(std::env::var_os("RELEASE_DIR").unwrap());
        let json: Value =
            serde_json::from_slice(&std::fs::read(dir.join("latest.json")).unwrap()).unwrap();
        let platforms = json["platforms"].as_object().unwrap();
        assert!(!platforms.is_empty());
        for target in platforms.keys() {
            verify_package(&dir, json.clone(), target);
        }
    }

    fn verify_package(dir: &std::path::Path, mut json: Value, target: &str) {
        let app = mock_app("0.0.0");
        let client = app.updater_builder().target(target).build().unwrap();
        let update = client.restore_update(json.clone()).unwrap().unwrap();
        assert_eq!(update.version, env!("CARGO_PKG_VERSION"));
        assert_eq!(
            update.download_url.as_str(),
            expected_url(&update.version, target)
        );
        let file = update
            .download_url
            .path_segments()
            .unwrap()
            .next_back()
            .unwrap();
        if target.starts_with("darwin-") {
            let installer = file.strip_suffix(".app.tar.gz").unwrap().to_string() + ".dmg";
            let mut dmg = update.clone();
            dmg.signature = std::fs::read_to_string(dir.join(format!("{installer}.sig")))
                .unwrap()
                .trim()
                .into();
            dmg.verify(&std::fs::read(dir.join(installer)).unwrap())
                .unwrap();
        }
        let mut data = std::fs::read(dir.join(file)).unwrap();
        update.verify(&data).unwrap();
        json["version"] = json!("999.0.0");
        assert!(client
            .restore_update(json)
            .unwrap()
            .unwrap()
            .verify(&data)
            .is_err());
        data[0] ^= 1;
        assert!(update.verify(&data).is_err());
    }
    #[cfg(target_os = "macos")]
    #[test]
    #[ignore = "downloads the published release and installs it into a disposable bundle"]
    fn check_published_release() {
        let version = env!("CARGO_PKG_VERSION");
        let dir = tempfile::tempdir().unwrap();
        let bundle = dir.path().join("HG SDLC Desktop.app");
        let exe = bundle.join("Contents/MacOS/hg-sdlc-desktop");
        std::fs::create_dir_all(exe.parent().unwrap()).unwrap();
        std::fs::write(&exe, "previous bundle").unwrap();
        let app = mock_app("0.0.0");
        let updater = app
            .updater_builder()
            .executable_path(&exe)
            .timeout(Duration::from_secs(30))
            .build()
            .unwrap();
        tauri::async_runtime::block_on(async {
            let update = updater.check().await.unwrap().unwrap();
            assert_eq!(update.version, version);
            assert_eq!(
                update.download_url.as_str(),
                expected_url(version, &tauri_plugin_updater::target().unwrap())
            );
            let bytes = update.download(|_, _| {}, || {}).await.unwrap();
            update.install(bytes).unwrap();
            assert!(client(version).check().await.unwrap().is_none());
        });
        let info = std::process::Command::new("/usr/libexec/PlistBuddy")
            .args(["-c", "Print :CFBundleShortVersionString"])
            .arg(bundle.join("Contents/Info.plist"))
            .output()
            .unwrap();
        assert!(info.status.success());
        assert_eq!(std::str::from_utf8(&info.stdout).unwrap().trim(), version);
        assert!(std::process::Command::new("codesign")
            .args(["--verify", "--deep", "--strict"])
            .arg(&bundle)
            .status()
            .unwrap()
            .success());
    }
}
