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
      vec!["/bin/sh", "-c", "exit 0"],
      "ROOT_EXITED",
      json!({"kind": "exitCode", "value": 0}),
    ),
    (
      vec!["/bin/sh", "-c", "exit 37"],
      "ROOT_EXITED",
      json!({"kind": "exitCode", "value": 37}),
    ),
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

#[test]
fn binary_input_and_both_output_pipes_keep_their_bytes_and_eof() {
  let mut launch = Launch::spawn_with(
    &["timeout", "--signal=KILL", "6s", "tee", "/dev/stderr"],
    |command| {
      command
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    },
  );
  launch.ready();
  launch.start();
  let payload: Vec<u8> = (0..=255).cycle().take(128 * 1024).collect();
  let mut stdin = launch.helper.stdin.take().unwrap();
  let mut stdout = launch.helper.stdout.take().unwrap();
  let mut stderr = launch.helper.stderr.take().unwrap();
  std::thread::scope(|scope| {
    let write = scope.spawn(|| {
      stdin.write_all(&payload).unwrap();
      drop(stdin);
    });
    let stdout = scope.spawn(|| {
      let mut bytes = Vec::new();
      stdout.read_to_end(&mut bytes).unwrap();
      bytes
    });
    let stderr = scope.spawn(|| {
      let mut bytes = Vec::new();
      stderr.read_to_end(&mut bytes).unwrap();
      bytes
    });
    assert_eq!(
      launch.confirmed("ROOT_EXITED"),
      json!({"kind": "exitCode", "value": 0})
    );
    write.join().unwrap();
    assert_eq!(stdout.join().unwrap(), payload);
    assert_eq!(stderr.join().unwrap(), payload);
  });
}

#[test]
fn supervisor_does_not_hold_payload_stdin_after_the_payload_closes_it() {
  let mut launch = Launch::spawn_with(
    &["/bin/sh", "-c", "exec 0<&-; echo $$ > root; exec sleep 60"],
    |command| {
      command.stdin(Stdio::piped());
    },
  );
  launch.ready();
  launch.start();
  launch.pid_from("root");
  let error = launch
    .helper
    .stdin
    .as_mut()
    .unwrap()
    .write_all(b"input")
    .unwrap_err();
  assert_eq!(error.kind(), std::io::ErrorKind::BrokenPipe);
  launch.send("STOP");
  launch.confirmed("STOP_REQUESTED");
}
