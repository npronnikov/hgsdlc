use tauri::ipc::Channel;

// mac-usernotifications::request_auth requests Alert and Sound only. Register Badge
// as well, so macOS exposes the Dock setting for this bundle.
#[cfg(target_os = "macos")]
async fn request_mac_permissions() -> Result<(), String> {
    use block2::RcBlock;
    use objc2_user_notifications::{UNAuthorizationOptions as Options, UNUserNotificationCenter};
    use std::cell::Cell;

    let (tx, rx) = futures_channel::oneshot::channel();
    let tx = Cell::new(Some(tx));
    UNUserNotificationCenter::currentNotificationCenter()
        .requestAuthorizationWithOptions_completionHandler(
            Options::Alert | Options::Sound | Options::Badge,
            &RcBlock::new(move |_, _| {
                if let Some(tx) = tx.take() {
                    let _ = tx.send(());
                }
            }),
        );
    rx.await.map_err(|e| e.to_string())
}

#[tauri::command]
pub fn set_gate_badge(window: tauri::Window, count: u32) -> Result<(), String> {
    #[cfg(any(target_os = "macos", target_os = "linux"))]
    window
        .set_badge_count((count > 0).then_some(i64::from(count)))
        .map_err(|e| e.to_string())?;
    #[cfg(target_os = "windows")]
    window
        .set_overlay_icon(crate::windows_badge::overlay(count))
        .map_err(|error| error.to_string())?;
    Ok(())
}

// No server address, access token, task payload or navigation URL is sent to the OS.
// Each alert has its own one-way callback, owned by the current signed-in WebView.
#[tauri::command]
pub async fn permission(request: bool) -> Result<&'static str, String> {
    #[cfg(target_os = "macos")]
    {
        use mac_usernotifications::{get_notification_settings, AuthorizationStatus};
        use std::sync::atomic::{AtomicBool, Ordering};
        static REGISTERED: AtomicBool = AtomicBool::new(false);
        mac_usernotifications::check_bundle().map_err(|e| e.to_string())?;
        let mut settings = get_notification_settings()
            .await
            .map_err(|e| e.to_string())?;
        // Upgrade the alert-only registration of existing installations once per process.
        // First-time authorization still requires the user's explicit opt-in.
        if request
            || (settings.authorization_status == AuthorizationStatus::Authorized
                && !REGISTERED.swap(true, Ordering::Relaxed))
        {
            request_mac_permissions().await?;
            REGISTERED.store(true, Ordering::Relaxed);
            settings = get_notification_settings()
                .await
                .map_err(|e| e.to_string())?;
        }
        Ok(match settings.authorization_status {
            AuthorizationStatus::Authorized | AuthorizationStatus::Provisional => "granted",
            AuthorizationStatus::NotDetermined => "default",
            _ => "denied",
        })
    }
    #[cfg(not(target_os = "macos"))]
    {
        // Windows and Linux have no WebView permission prompt. Require an in-app opt-in.
        Ok(if request { "granted" } else { "default" })
    }
}

#[tauri::command]
pub async fn notify_gate(
    _app: tauri::AppHandle,
    title: String,
    body: String,
    clicked: Channel<()>,
) -> Result<String, String> {
    #[cfg(target_os = "macos")]
    {
        let notification = mac_usernotifications::Notification::new()
            .title(title)
            .message(body)
            .default_sound()
            .send()
            .await
            .map_err(|e| e.to_string())?;
        let id = notification.notification_id().to_owned();
        tauri::async_runtime::spawn(async move {
            if let Ok(response) = notification.response().await {
                if response.is_default_action() {
                    let _ = clicked.send(());
                }
            }
        });
        Ok(id)
    }
    #[cfg(target_os = "windows")]
    {
        tauri_winrt_notification::Toast::new(&_app.config().identifier)
            .title(&title)
            .text1(&body)
            .on_activated(move |_| {
                let _ = clicked.send(());
                Ok(())
            })
            .show()
            .map_err(|e| e.to_string())?;
        Ok(String::new())
    }
    #[cfg(target_os = "linux")]
    {
        let alert = notify_rust::Notification::new()
            .appname("HG SDLC Desktop")
            .summary(&title)
            .body(&body)
            .action("default", "Open")
            .timeout(30000)
            .show()
            .map_err(|e| e.to_string())?;
        std::thread::spawn(move || {
            alert.wait_for_action(|action| {
                if action == "default" {
                    let _ = clicked.send(());
                }
            });
        });
        Ok(String::new())
    }
}

#[tauri::command]
pub async fn dismiss_gate(id: String) {
    #[cfg(target_os = "macos")]
    mac_usernotifications::close_delivered(&id).await;
    #[cfg(not(target_os = "macos"))]
    let _ = id;
}
