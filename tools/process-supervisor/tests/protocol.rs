#![cfg(target_os = "linux")]

mod support;

use serde_json::Value;
use std::io::BufRead;
use support::{binary, request, Launch, NONCE, TICKET};

#[test]
fn cli_reports_version_and_passes_kernel_self_check() {
  let version = binary().arg("--version").output().unwrap();
  assert!(version.status.success());
  assert_eq!(
    String::from_utf8_lossy(&version.stdout).trim(),
    format!("hgsdlc-process-supervisor {}", env!("CARGO_PKG_VERSION"))
  );
  let self_check = binary().arg("self-check").output().unwrap();
  assert!(self_check.status.success(), "{self_check:?}");
}

#[test]
fn stop_before_start_is_terminal_even_with_start_in_the_same_read() {
  let mut launch = Launch::spawn(&["/bin/sh", "-c", "touch started"]);
  launch.ready();
  launch.write(&[request("STOP"), request("START")].concat());
  assert_eq!(launch.confirmed("NEVER_STARTED"), Value::Null);
  assert!(!launch.directory.join("started").exists());
}

#[test]
fn owner_disconnect_with_a_partial_start_prevents_spawn() {
  let mut launch = Launch::spawn(&["/bin/sh", "-c", "touch started"]);
  launch.ready();
  let start = request("START");
  launch.write(&start[..start.len() - 1]);
  launch.owner.take();
  assert!(!launch.wait().success());
  assert!(!launch.directory.join("started").exists());
}

#[test]
fn complete_start_buffered_before_disconnect_cannot_spawn() {
  let mut launch = Launch::spawn(&["/bin/sh", "-c", "touch started"]);
  launch.ready();
  // Suspend this test's own helper so START and EOF are both visible when it reads.
  let resume = support::suspend_helper(&launch.helper);
  launch.send("START");
  launch.owner.take();
  drop(resume);
  assert!(!launch.wait().success());
  assert!(!launch.directory.join("started").exists());
}

#[test]
fn rejects_bounded_invalid_frames_before_start() {
  let wrong_version =
    format!("{{\"v\":1,\"type\":\"START\",\"nonce\":\"{NONCE}\",\"ticket\":\"{TICKET}\"}}\n");
  let wrong_ticket =
    format!("{{\"v\":1,\"type\":\"START\",\"nonce\":\"{NONCE}\",\"ticket\":\"other\"}}\n");
  let wrong_nonce =
    format!("{{\"v\":1,\"type\":\"START\",\"nonce\":\"other\",\"ticket\":\"{TICKET}\"}}\n");
  for frame in [
    wrong_version.into_bytes(),
    wrong_ticket.into_bytes(),
    wrong_nonce.into_bytes(),
    vec![b' '; 4097],
  ] {
    let mut launch = Launch::spawn(&["/bin/sh", "-c", "touch started"]);
    launch.ready();
    launch.write(&frame);
    launch.receive("ERROR");
    assert!(!launch.wait().success());
    assert!(!launch.directory.join("started").exists());
  }
}

#[test]
fn incomplete_frame_while_running_times_out_and_cleans_up() {
  let mut launch = Launch::spawn(&["/bin/sh", "-c", "echo $$ > root; exec sleep 60"]);
  launch.ready();
  launch.start();
  let root = launch.pid_from("root");
  launch.write(b"{");
  launch.receive("ERROR");
  assert!(!launch.wait().success());
  support::assert_reaped(root);
}

#[test]
fn handles_a_fragmented_start_and_rejects_repeated_start() {
  let mut launch = Launch::spawn(&["/bin/sh", "-c", "echo $$ > root; exec sleep 60"]);
  launch.ready();
  let frame = request("START");
  let split = frame.len() - 1;
  launch.write(&frame[..split]);
  launch.write(&frame[split..]);
  launch.receive("STARTED");
  let pid = launch.pid_from("root");
  launch.send("START");
  launch.receive("ERROR");
  assert!(!launch.wait().success());
  let mut remaining = String::new();
  assert_eq!(
    launch
      .owner
      .as_mut()
      .unwrap()
      .read_line(&mut remaining)
      .unwrap(),
    0
  );
  support::assert_reaped(pid);
}

#[test]
fn accepts_escaped_identity_values_in_json() {
  let mut launch = Launch::spawn(&["/bin/sh", "-c", "exit 17"]);
  launch.ready();
  let frame = String::from_utf8(request("START")).unwrap();
  launch.write(
    frame
      .replace(TICKET, &format!("\\u0064{}", &TICKET[1..]))
      .as_bytes(),
  );
  launch.receive("STARTED");
  assert_eq!(
    launch.confirmed("ROOT_EXITED"),
    serde_json::json!({"kind": "exitCode", "value": 17})
  );
}

#[test]
fn rejects_old_start_and_missing_mode() {
  for v in [1, 2] {
    let mut launch = Launch::spawn(&["/bin/sh", "-c", "touch started"]);
    launch.ready();
    let frame = serde_json::json!({"v":v,"type":"START","ticket":TICKET,"nonce":NONCE});
    launch.write(format!("{frame}\n").as_bytes());
    assert!(!launch.wait().success());
    assert!(!launch.directory.join("started").exists());
  }
}
