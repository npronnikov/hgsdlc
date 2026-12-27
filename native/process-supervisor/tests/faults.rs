#![cfg(target_os = "linux")]

mod support;

use serde_json::json;
use std::fs::{self, File};
use std::io::{self, BufRead};
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
use std::os::unix::process::CommandExt;
use std::path::Path;
use std::process::Stdio;
use std::thread;
use std::time::{Duration, Instant};
use support::{assert_reaped, binary, suspend_helper, wait_for, Launch};

const HELD_PAYLOAD: &[&str] = &[
  "/bin/bash",
  "-c",
  "exec 3<&0; echo $$ > root; read -t 12 -r -u 3 line; echo released > released",
];

#[test]
fn self_check_requires_a_unix_control_socket() {
  assert_self_check_fails(
    libc::SYS_socket,
    Some(libc::AF_UNIX as u32),
    "control socket",
  );
}

#[test]
fn self_check_requires_confirmed_stop() {
  assert_self_check_fails(libc::SYS_kill, None, "Stop");
}

#[test]
fn self_check_requires_socket_cleanup() {
  let directory = std::env::temp_dir().join(format!("hgsdlc-cleanup-{}", std::process::id()));
  fs::create_dir(&directory).unwrap();
  let mut command = binary();
  command.arg("self-check").env("TMPDIR", &directory);
  // The test owns the containing directory and removes it without the filter.
  unsafe {
    command.pre_exec(|| {
      #[cfg(target_arch = "x86_64")]
      install_syscall_fault(libc::SYS_unlink, None, libc::EACCES)?;
      install_syscall_fault(libc::SYS_unlinkat, None, libc::EACCES)
    });
  }
  let output = command.output();
  fs::remove_dir_all(directory).unwrap();
  let output = output.unwrap();
  assert!(!output.status.success(), "{output:?}");
  let stderr = String::from_utf8_lossy(&output.stderr);
  assert!(stderr.contains("removing control socket"), "{stderr}");
}

#[test]
fn self_check_rejects_an_invalid_supplied_probe_directory() {
  let output = binary()
    .arg("self-check")
    .env(
      "HGSDLC_SUPERVISOR_CHECK_DIRECTORY",
      "relative-probe-directory",
    )
    .output()
    .unwrap();
  assert!(!output.status.success(), "{output:?}");
  let stderr = String::from_utf8_lossy(&output.stderr);
  assert!(
    stderr.contains("probe directory must be absolute"),
    "{stderr}"
  );
}

#[test]
fn self_check_waits_for_helpers_even_if_the_caller_ignored_sigchld() {
  let mut command = binary();
  command.arg("self-check");
  // Adjust only the forked test command's inherited disposition.
  unsafe {
    command.pre_exec(|| {
      if libc::signal(libc::SIGCHLD, libc::SIG_IGN) == libc::SIG_ERR {
        return Err(io::Error::last_os_error());
      }
      Ok(())
    });
  }
  let output = command.output().unwrap();
  assert!(output.status.success(), "{output:?}");
}

#[test]
fn self_check_abort_reaps_suspended_payload_after_its_helper_exits() {
  let mut command = binary();
  command.arg("self-check").stderr(Stdio::piped());
  // Keep the first Stop pending long enough to suspend the two probe payloads.
  // The probe owner can still send KILL if a suspended payload is orphaned.
  unsafe {
    command.pre_exec(|| {
      install_argument_fault(
        libc::SYS_kill,
        Some((1, libc::SIGTERM as u32)),
        libc::EACCES,
      )
    });
  }
  let check = command.spawn().unwrap();
  let mut payloads = pin_probe_payloads(check.id() as i32);
  for payload in &mut payloads {
    payload.stop().unwrap();
  }

  let output = check.wait_with_output().unwrap();
  assert!(!output.status.success(), "{output:?}");
  for payload in &payloads {
    let mut exited = libc::pollfd {
      fd: payload.fd.as_raw_fd(),
      events: libc::POLLIN,
      revents: 0,
    };
    // SAFETY: the live fd holds the exact payload pinned before it was stopped.
    assert_eq!(
      unsafe { libc::poll(&mut exited, 1, 0) },
      1,
      "probe payload escaped cleanup"
    );
    assert_ne!(
      exited.revents & libc::POLLIN,
      0,
      "probe payload still running"
    );
  }
}

#[test]
fn killed_helper_closes_control_without_leaking_it_to_a_live_payload() {
  let mut launch = Launch::spawn_with(HELD_PAYLOAD, |command| {
    command.stdin(Stdio::piped());
  });
  launch.ready();
  launch.start();
  let payload = launch.pid_from("root");
  launch.helper.kill().unwrap();
  assert!(!launch.wait().success());
  assert_control_eof(&mut launch);
  assert!(
    Path::new(&format!("/proc/{payload}")).exists(),
    "the fixture must still be holding the payload open when the control stream ends"
  );
  release_payload(&mut launch);
}

#[test]
fn suspended_helper_cannot_confirm_cleanup_until_it_resumes() {
  let mut launch = Launch::spawn(&["/bin/sh", "-c", "echo $$ > root; exec sleep 60"]);
  launch.ready();
  launch.start();
  let root = launch.pid_from("root");
  let resume = suspend_helper(&launch.helper);
  launch.send("STOP");
  let owner = launch.owner.as_mut().unwrap();
  owner
    .get_ref()
    .set_read_timeout(Some(Duration::from_millis(150)))
    .unwrap();
  let failure = owner.read_line(&mut String::new()).unwrap_err();
  assert!(matches!(
    failure.kind(),
    io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut
  ));
  owner
    .get_ref()
    .set_read_timeout(Some(Duration::from_secs(8)))
    .unwrap();
  drop(resume);
  assert_eq!(
    launch.confirmed("STOP_REQUESTED"),
    json!({"kind": "signal", "value": libc::SIGTERM})
  );
  assert_reaped(root);
}

#[test]
fn empty_proc_listing_never_confirms_while_a_child_is_live() {
  assert_live_cleanup_fault(
    libc::SYS_read,
    Some(0),
    0,
    "cleanup not confirmed before deadline",
  );
}

#[test]
fn proc_read_error_cannot_confirm_cleanup() {
  assert_live_cleanup_fault(
    libc::SYS_read,
    Some(0),
    libc::EIO,
    "signaling direct children",
  );
}

#[test]
fn wait_error_cannot_confirm_cleanup() {
  // A reap error does not prevent verified TERM/KILL. This case only
  // requires a nonzero exit and no confirmation after the wait failure.
  let _ = cleanup_fault(libc::SYS_wait4, None, libc::EIO, "os error 5");
}

#[test]
fn kill_error_cannot_confirm_cleanup() {
  assert_live_cleanup_fault(
    libc::SYS_kill,
    None,
    libc::EPERM,
    "signaling direct children",
  );
}

#[test]
fn close_range_fallback_closes_a_descriptor_above_the_current_fd_limit() {
  let file = File::open("/dev/null").unwrap();
  let inherited = file.as_raw_fd();
  let mut launch = Launch::spawn_with(
    &["/bin/sh", "-c", "test ! -e /proc/self/fd/512"],
    |command| {
      // Only the helper fixture inherits the duplicated descriptor, reduced
      // descriptor limit and seccomp rule forcing the fallback path.
      unsafe {
        command.pre_exec(move || {
          if libc::dup2(inherited, 512) < 0 {
            return Err(io::Error::last_os_error());
          }
          let limit = libc::rlimit {
            rlim_cur: 64,
            rlim_max: 64,
          };
          if libc::setrlimit(libc::RLIMIT_NOFILE, &limit) < 0 {
            return Err(io::Error::last_os_error());
          }
          install_syscall_fault(libc::SYS_close_range, None, libc::ENOSYS)
        });
      }
    },
  );
  launch.ready();
  let helper_fd = format!("/proc/{}/fd/512", launch.helper.id());
  assert!(
    !Path::new(&helper_fd).exists(),
    "helper retained the high descriptor"
  );
  launch.start();
  assert_eq!(
    launch.confirmed("ROOT_EXITED"),
    json!({"kind": "exitCode", "value": 0})
  );
}

fn assert_live_cleanup_fault(syscall: libc::c_long, fd: Option<u32>, errno: i32, expected: &str) {
  let mut launch = cleanup_fault(syscall, fd, errno, expected);
  // Faults in the PID listing or the signal prevent termination. Release the
  // fixture via its stdin latch, without signaling any reparented PID.
  assert!(!launch.directory.join("released").exists());
  release_payload(&mut launch);
}

fn cleanup_fault(syscall: libc::c_long, fd: Option<u32>, errno: i32, expected: &str) -> Launch {
  let mut launch = Launch::spawn_with(HELD_PAYLOAD, |command| {
    command.stdin(Stdio::piped());
    // Install only in this test's child. The fixture uses FD 3 for its exit
    // latch, so masking reads on FD 0 affects the helper's post-fork procfs read.
    unsafe {
      command.pre_exec(move || install_syscall_fault(syscall, fd, errno));
    }
  });
  launch.ready();
  launch.start();
  launch.pid_from("root");
  launch.send("STOP");
  let error = launch.receive("ERROR");
  assert!(
    error["message"].as_str().unwrap().contains(expected),
    "{error}"
  );
  assert!(!launch.wait().success());
  assert_control_eof(&mut launch);
  launch
}

fn release_payload(launch: &mut Launch) {
  drop(launch.helper.stdin.take().unwrap());
  assert_eq!(wait_for(&launch.directory.join("released")), "released\n");
}

fn assert_control_eof(launch: &mut Launch) {
  let mut unexpected = String::new();
  assert_eq!(
    launch
      .owner
      .as_mut()
      .unwrap()
      .read_line(&mut unexpected)
      .unwrap(),
    0,
    "unexpected control evidence: {unexpected}"
  );
}

fn assert_self_check_fails(syscall: libc::c_long, argument: Option<u32>, expected: &str) {
  let mut command = binary();
  command.arg("self-check");
  // Restrict only the self-check and its test payloads.
  unsafe {
    command.pre_exec(move || install_syscall_fault(syscall, argument, libc::EACCES));
  }
  let output = command.output().unwrap();
  assert!(!output.status.success(), "{output:?}");
  let stderr = String::from_utf8_lossy(&output.stderr);
  assert!(stderr.contains(expected), "{stderr}");
}

fn install_syscall_fault(syscall: libc::c_long, fd: Option<u32>, errno: i32) -> io::Result<()> {
  install_argument_fault(syscall, fd.map(|value| (0, value)), errno)
}

fn install_argument_fault(
  syscall: libc::c_long,
  argument: Option<(u32, u32)>,
  errno: i32,
) -> io::Result<()> {
  let load_word = (libc::BPF_LD | libc::BPF_W | libc::BPF_ABS) as u16;
  let compare = (libc::BPF_JMP | libc::BPF_JEQ | libc::BPF_K) as u16;
  let ret = (libc::BPF_RET | libc::BPF_K) as u16;
  let mut filter = [
    libc::sock_filter {
      code: load_word,
      jt: 0,
      jf: 0,
      k: 0,
    }, // seccomp_data.nr
    libc::sock_filter {
      code: compare,
      jt: 0,
      jf: 3,
      k: syscall as u32,
    },
    libc::sock_filter {
      code: load_word,
      jt: 0,
      jf: 0,
      k: 16 + 8 * argument.map_or(0, |(index, _)| index),
    }, // seccomp_data.args[index], low word
    libc::sock_filter {
      code: compare,
      jt: 0,
      jf: u8::from(argument.is_some()),
      k: argument.map_or(0, |(_, value)| value),
    },
    libc::sock_filter {
      code: ret,
      jt: 0,
      jf: 0,
      k: libc::SECCOMP_RET_ERRNO | errno as u32,
    },
    libc::sock_filter {
      code: ret,
      jt: 0,
      jf: 0,
      k: libc::SECCOMP_RET_ALLOW,
    },
  ];
  let program = libc::sock_fprog {
    len: filter.len() as u16,
    filter: filter.as_mut_ptr(),
  };
  // SAFETY: Linux copies this fixed program synchronously. Restrict only the
  // current fixture process and its descendants. No privileges are acquired.
  unsafe {
    if libc::prctl(libc::PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) < 0
      || libc::prctl(libc::PR_SET_SECCOMP, libc::SECCOMP_MODE_FILTER, &program) < 0
    {
      return Err(io::Error::last_os_error());
    }
  }
  Ok(())
}

fn children(pid: i32) -> Vec<i32> {
  fs::read_to_string(format!("/proc/{pid}/task/{pid}/children"))
    .unwrap_or_default()
    .split_whitespace()
    .map(|child| child.parse().unwrap())
    .collect()
}

fn pin_probe_payloads(check: i32) -> Vec<PinnedProcess> {
  let deadline = Instant::now() + Duration::from_millis(1500);
  while Instant::now() < deadline {
    let helpers = children(check);
    if let [first, second] = helpers.as_slice() {
      let payloads: Option<Vec<_>> = [first, second]
        .into_iter()
        .map(|&helper| {
          let members = children(helper);
          let [payload] = members.as_slice() else {
            return None;
          };
          let pinned = PinnedProcess::open(*payload).ok()?;
          (children(check).contains(&helper) && children(helper).contains(payload))
            .then_some(pinned)
        })
        .collect();
      if let Some(payloads) = payloads {
        return payloads;
      }
    }
    thread::sleep(Duration::from_millis(5));
  }
  panic!("the two probe payloads did not become visible");
}

struct PinnedProcess {
  fd: OwnedFd,
  stopped: bool,
}

impl PinnedProcess {
  fn open(pid: i32) -> io::Result<Self> {
    // SAFETY: pidfd_open returns a new owned process descriptor on success.
    let fd = unsafe { libc::syscall(libc::SYS_pidfd_open, pid, 0) } as i32;
    if fd < 0 {
      return Err(io::Error::last_os_error());
    }
    Ok(Self {
      fd: unsafe { OwnedFd::from_raw_fd(fd) },
      stopped: false,
    })
  }

  fn stop(&mut self) -> io::Result<()> {
    self.signal(libc::SIGSTOP)?;
    self.stopped = true;
    Ok(())
  }

  fn signal(&self, signal: libc::c_int) -> io::Result<()> {
    // SAFETY: only the process pinned by this live descriptor receives a signal.
    if unsafe {
      libc::syscall(
        libc::SYS_pidfd_send_signal,
        self.fd.as_raw_fd(),
        signal,
        std::ptr::null::<libc::siginfo_t>(),
        0,
      )
    } < 0
    {
      return Err(io::Error::last_os_error());
    }
    Ok(())
  }
}

impl Drop for PinnedProcess {
  fn drop(&mut self) {
    if self.stopped {
      let _ = self.signal(libc::SIGKILL);
    }
  }
}

#[test]
fn invalid_permissions_prevent_the_first_instruction() {
  let mut launch = Launch::spawn(&["/bin/sh", "-c", "touch started"]);
  launch.ready();
  let mut frame: serde_json::Value = serde_json::from_slice(&support::request("START")).unwrap();
  frame["sandbox"] =
    json!({"mode":"landlock", "workspace":"../", "state":"/tmp", "readOnlyRoots":[]});
  launch.write(format!("{frame}\n").as_bytes());
  assert!(!launch.wait().success());
  assert!(!launch.directory.join("started").exists());
}

#[test]
fn self_check_requires_a_working_abi_and_the_ability_to_add_rules() {
  for syscall in [
    libc::SYS_landlock_create_ruleset,
    libc::SYS_landlock_add_rule,
  ] {
    let mut command = binary();
    command.args(["self-check", "landlock"]);
    // SAFETY: this test restricts only the single-threaded pre-exec child.
    unsafe {
      command.pre_exec(move || install_syscall_fault(syscall, None, libc::ENOSYS));
    }
    assert!(!command.output().unwrap().status.success());
  }
}

#[test]
fn denied_restriction_exits_without_payload_even_after_started() {
  let mut launch = Launch::spawn_with(&["/bin/sh", "-c", "touch started"], |command| {
    // SAFETY: the single-threaded pre-exec child installs a test-only syscall filter.
    unsafe {
      command
        .pre_exec(|| install_syscall_fault(libc::SYS_landlock_restrict_self, None, libc::EPERM));
    }
  });
  let state = launch.directory.with_extension("state");
  fs::create_dir(&state).unwrap();
  launch.ready();
  let mut frame: serde_json::Value = serde_json::from_slice(&support::request("START")).unwrap();
  frame["sandbox"] = json!({"mode":"landlock","agent":true,"workspace":launch.directory,"state":state,"readOnlyRoots":[]});
  launch.write(format!("{frame}\n").as_bytes());
  launch.receive("STARTED");
  assert_eq!(
    launch.confirmed("SANDBOX_FAILED"),
    json!({"kind":"sandboxError","stage":"restrict","value":libc::EPERM})
  );
  assert!(!launch.directory.join("started").exists());
  fs::remove_dir(state).unwrap();
}
