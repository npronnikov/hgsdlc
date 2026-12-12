#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod notifications;
mod updater;
#[cfg(any(test, target_os = "windows"))]
mod windows_badge;

use tauri::{
    menu::{Menu, MenuItem},
    tray::TrayIconBuilder,
    AppHandle, Manager, WindowEvent,
};

#[tauri::command]
fn show_main(app: AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.unminimize();
        let _ = window.show();
        let _ = window.set_focus();
    }
}

fn main() {
    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _, _| {
            show_main(app.clone());
        }))
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_http::init())
        .plugin(tauri_plugin_opener::init())
        .invoke_handler(tauri::generate_handler![
            show_main,
            notifications::permission,
            notifications::set_gate_badge,
            notifications::notify_gate,
            notifications::dismiss_gate
        ])
        .setup(|app| {
            let show = MenuItem::with_id(app, "show", "Показать HG SDLC", true, None::<&str>)?;
            let quit = MenuItem::with_id(app, "quit", "Завершить работу", true, None::<&str>)?;
            let version = MenuItem::with_id(
                app,
                "version",
                format!("HG SDLC Desktop {}", app.package_info().version),
                false,
                None::<&str>,
            )?;
            let check =
                MenuItem::with_id(app, "update", "Проверить обновления…", true, None::<&str>)?;
            let menu = Menu::with_items(app, &[&version, &show, &check, &quit])?;
            updater::start(app.handle(), check);
            TrayIconBuilder::new()
                .icon(app.default_window_icon().expect("desktop icon").clone())
                .tooltip("HG SDLC Desktop")
                .menu(&menu)
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "show" => show_main(app.clone()),
                    "update" => updater::check_now(app),
                    "quit" => app.exit(0),
                    _ => {}
                })
                .build(app)?;
            Ok(())
        })
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                if window.label() == "main" {
                    api.prevent_close();
                    let _ = window.hide();
                }
            }
        })
        .build(tauri::generate_context!())
        .expect("HG SDLC Desktop failed to start")
        .run(|_app, _event| {
            #[cfg(target_os = "macos")]
            if let tauri::RunEvent::Reopen { .. } = _event {
                show_main(_app.clone());
            }
        });
}
