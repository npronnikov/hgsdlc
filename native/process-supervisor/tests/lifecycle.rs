// Copyright (c) 2026 The Open Engine Company. See LICENSE-zeroshot.
#![cfg(target_os = "linux")]

mod support;

use serde_json::json;
use std::io::{Read, Write};
use std::os::fd::AsRawFd;
use std::os::unix::process::CommandExt;
use std::process::Stdio;
use support::{assert_reaped, Launch};

#[test]
fn distinguishes_normal_exit_signal_and_exec_failure() {
  for (argv, reason, exit) in [
    (
      vec!["/bin/sh", "-c", "exit 127"],
      "ROOT_EXITED",
      json!({"kind": "exitCode", "value": 127}),
    ),
    (
      vec!["/bin/sh", "-c", "kill -TERM $$"],
      "ROOT_EXITED",
      json!({"kind": "signal", "value": libc::SIGTERM}),
    ),
    (
      vec!["/unavailable-hgsdlc-test-executable"],
      "EXEC_FAILED",
      json!({"kind": "execError", "value": libc::ENOENT}),
    ),
  ] {
    let mut launch = Launch::spawn(&argv);
    launch.ready();
    launch.start();
    assert_eq!(launch.confirmed(reason), exit);
  }
}

#[test]
fn argv_cwd_environment_and_stdio_reach_only_the_payload() {
  let argv = [
        "/bin/sh",
        "-c",
        "read -r line; printf '%s\\n' \"$PWD\" \"$1\" \"$WORKER_PROBE\" \"$line\" \"${HGSDLC_SUPERVISOR_NONCE-unset}\"; printf 'payload stderr' >&2",
        "payload",
        "hostile-looking argv ; $&",
    ];
  let mut launch = Launch::spawn_with(&argv, |command| {
    command
      .stdin(Stdio::piped())
      .stdout(Stdio::piped())
      .stderr(Stdio::piped())
      .env("WORKER_PROBE", "environment");
  });
  let mut stdin = launch.helper.stdin.take().unwrap();
  stdin.write_all(b"payload stdin\n").unwrap();
  drop(stdin);
  launch.ready();
  launch.start();
  assert_eq!(
    launch.confirmed("ROOT_EXITED"),
    json!({"kind": "exitCode", "value": 0})
  );
  let mut stdout = String::new();
  launch
    .helper
    .stdout
    .as_mut()
    .unwrap()
    .read_to_string(&mut stdout)
    .unwrap();
  let mut stderr = String::new();
  launch
    .helper
    .stderr
    .as_mut()
    .unwrap()
    .read_to_string(&mut stderr)
    .unwrap();
  assert_eq!(
    stdout,
    format!(
      "{}\nhostile-looking argv ; $&\nenvironment\npayload stdin\nunset\n",
      launch.directory.canonicalize().unwrap().display()
    )
  );
  assert_eq!(stderr, "payload stderr");
}

#[test]
fn supervisor_does_not_keep_stdout_open_while_payload_keeps_running() {
  let mut launch = Launch::spawn_with(
    &["/bin/sh", "-c", "exec 1>&-; echo $$ > root; exec sleep 60"],
    |command| {
      command.stdout(Stdio::piped());
    },
  );
  launch.ready();
  launch.start();
  launch.pid_from("root");
  let stdout = launch.helper.stdout.as_ref().unwrap();
  let mut poll = libc::pollfd {
    fd: stdout.as_raw_fd(),
    events: libc::POLLIN,
    revents: 0,
  };
  assert_eq!(unsafe { libc::poll(&mut poll, 1, 1500) }, 1);
  assert_ne!(poll.revents & libc::POLLHUP, 0);
  launch.send("STOP");
  launch.confirmed("STOP_REQUESTED");
}

#[test]
fn closed_standard_streams_and_an_inherited_fd_cannot_leak_control_or_locks() {
  let file = std::fs::File::open("/dev/null").unwrap();
  let inherited = file.as_raw_fd();
  let mut launch = Launch::spawn_with(&[
        "/bin/sh",
        "-c",
        "test ! -e /proc/self/fd/253 && for fd in 0 1 2; do test ! -S \"/proc/self/fd/$fd\" || exit 81; done",
    ], |command| {
        // Only this test process is modified, immediately before executing the helper.
        unsafe {
            command.pre_exec(move || {
                if libc::dup2(inherited, 253) < 0 {
                    return Err(std::io::Error::last_os_error());
                }
                for fd in 0..3 {
                    libc::close(fd);
                }
                Ok(())
            });
        }
    });
  launch.ready();
  launch.start();
  assert_eq!(
    launch.confirmed("ROOT_EXITED"),
    json!({"kind": "exitCode", "value": 0})
  );
}

#[test]
fn helper_term_cleans_up_its_command() {
  let mut launch = Launch::spawn(&["/bin/sh", "-c", "echo $$ > root; exec sleep 60"]);
  launch.ready();
  launch.start();
  let root = launch.pid_from("root");
  assert_eq!(
    unsafe { libc::kill(launch.helper.id() as i32, libc::SIGTERM) },
    0
  );
  launch.confirmed("SIGNAL");
  assert_reaped(root);
}

#[test]
fn normal_root_exit_reaps_a_detached_descendant_before_confirmation() {
  let mut launch = Launch::spawn(&[
        "/bin/sh",
        "-c",
        "setsid /bin/sh -c 'echo $$ > detached; exec sleep 60' & while [ ! -s detached ]; do sleep 0.02; done; exit 42",
    ]);
  launch.ready();
  launch.start();
  let child = launch.pid_from("detached");
  assert_eq!(
    launch.confirmed("ROOT_EXITED"),
    json!({"kind": "exitCode", "value": 42})
  );
  assert_reaped(child);
}
