#![cfg(target_os = "linux")]

mod support;

use serde_json::json;
use std::fs::File;
use std::io::{self, BufRead};
use std::os::fd::AsRawFd;
use std::os::unix::process::CommandExt;
use std::path::Path;
use std::process::Stdio;
use std::time::Duration;
use support::{assert_reaped, suspend_helper, wait_for, Launch};

const HELD_PAYLOAD: &[&str] = &[
  "/bin/bash",
  "-c",
  "exec 3<&0; echo $$ > root; read -t 12 -r -u 3 line; echo released > released",
];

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

fn install_syscall_fault(syscall: libc::c_long, fd: Option<u32>, errno: i32) -> io::Result<()> {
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
      k: 16,
    }, // seccomp_data.args[0], low word
    libc::sock_filter {
      code: compare,
      jt: 0,
      jf: u8::from(fd.is_some()),
      k: fd.unwrap_or(0),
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
