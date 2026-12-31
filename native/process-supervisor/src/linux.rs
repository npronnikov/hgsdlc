// Copyright (c) 2026 The Open Engine Company. See LICENSE-zeroshot.

use crate::fd;
use serde::Serialize;
use std::ffi::{CString, OsString};
use std::fs::File;
use std::io::{self, Read};
use std::os::fd::{AsRawFd, OwnedFd, RawFd};
use std::os::unix::ffi::OsStrExt;
use std::ptr;
use std::time::Instant;

const CHILDREN: &str = "/proc/thread-self/children";
const MANAGED_SIGNALS: [libc::c_int; 4] =
  [libc::SIGCHLD, libc::SIGTERM, libc::SIGINT, libc::SIGHUP];
const REAP_BATCH: usize = 128;

pub struct Signals {
  fd: OwnedFd,
  child_mask: libc::sigset_t,
}

impl Signals {
  pub fn install() -> io::Result<Self> {
    // SAFETY: this is the only thread. Block signals before resetting their
    // dispositions and keep SIGCHLD waitable, even if the owner ignored it.
    unsafe {
      let mut watched = std::mem::zeroed::<libc::sigset_t>();
      let mut child_mask = std::mem::zeroed::<libc::sigset_t>();
      checked(libc::sigemptyset(&mut watched))?;
      for signal in MANAGED_SIGNALS {
        checked(libc::sigaddset(&mut watched, signal))?;
      }
      checked(libc::sigprocmask(
        libc::SIG_BLOCK,
        &watched,
        &mut child_mask,
      ))?;
      for signal in MANAGED_SIGNALS.into_iter().chain([libc::SIGPIPE]) {
        reset_signal(signal)?;
        checked(libc::sigdelset(&mut child_mask, signal))?;
      }
      let fd = fd::above_stdio(fd::owned(libc::signalfd(
        -1,
        &watched,
        libc::SFD_CLOEXEC | libc::SFD_NONBLOCK,
      ))?)?;
      Ok(Self { fd, child_mask })
    }
  }

  pub fn raw_fd(&self) -> RawFd {
    self.fd.as_raw_fd()
  }

  pub fn stop_requested(&self) -> io::Result<bool> {
    let mut stop = false;
    // A bounded batch lets control traffic and cleanup progress during a signal storm.
    for _ in 0..32 {
      let mut signal = std::mem::MaybeUninit::<libc::signalfd_siginfo>::uninit();
      let size = std::mem::size_of::<libc::signalfd_siginfo>();
      // SAFETY: this descriptor delivers whole fixed-size signalfd records.
      let count = unsafe { libc::read(self.raw_fd(), signal.as_mut_ptr().cast(), size) };
      if count == size as isize {
        let number = unsafe { signal.assume_init() }.ssi_signo;
        stop |= number != libc::SIGCHLD as u32;
      } else if count < 0 {
        let error = io::Error::last_os_error();
        match error.kind() {
          io::ErrorKind::Interrupted => continue,
          io::ErrorKind::WouldBlock => return Ok(stop),
          _ => return Err(error),
        }
      } else {
        return Err(io::Error::other("short signalfd read"));
      }
    }
    Ok(stop)
  }
}

pub fn reset_signal(signal: libc::c_int) -> io::Result<()> {
  // SAFETY: sigaction reads an initialized action to set this process's disposition.
  unsafe {
    let mut action = std::mem::zeroed::<libc::sigaction>();
    action.sa_sigaction = libc::SIG_DFL;
    checked(libc::sigemptyset(&mut action.sa_mask))?;
    checked(libc::sigaction(signal, &action, ptr::null_mut()))
  }
}

pub fn poll(descriptors: &mut [libc::pollfd], deadline: Instant) -> io::Result<bool> {
  loop {
    let timeout = deadline.saturating_duration_since(Instant::now());
    let millis = timeout.as_nanos().div_ceil(1_000_000).min(i32::MAX as u128) as i32;
    // SAFETY: the mutable pollfd slice remains live for the duration of poll.
    let result = unsafe { libc::poll(descriptors.as_mut_ptr(), descriptors.len() as _, millis) };
    if result >= 0 {
      return Ok(result != 0);
    }
    let error = io::Error::last_os_error();
    if error.kind() != io::ErrorKind::Interrupted {
      return Err(error);
    }
    if Instant::now() >= deadline {
      return Ok(false);
    }
  }
}

pub fn enable_subreaper() -> io::Result<()> {
  let mut enabled: libc::c_int = 0;
  // SAFETY: these commands change and read only this process's subreaper flag.
  unsafe {
    checked(libc::prctl(libc::PR_SET_CHILD_SUBREAPER, 1, 0, 0, 0))?;
    checked(libc::prctl(
      libc::PR_GET_CHILD_SUBREAPER,
      &mut enabled as *mut libc::c_int,
      0,
      0,
      0,
    ))?;
  }
  if enabled != 1 {
    return Err(io::Error::other(
      "kernel did not enable the child subreaper",
    ));
  }
  File::open(CHILDREN).map_err(|error| io::Error::other(format!("opening {CHILDREN}: {error}")))?;
  Ok(())
}

pub struct Payload {
  argv: Vec<CString>,
  paths: Vec<CString>,
}

impl Payload {
  pub fn new(argv: &[OsString]) -> io::Result<Self> {
    let program = argv[0].as_os_str();
    if program.is_empty() {
      return Err(io::Error::new(
        io::ErrorKind::InvalidInput,
        "empty payload executable",
      ));
    }
    let args = argv
      .iter()
      .map(|arg| CString::new(arg.as_bytes()))
      .collect::<Result<Vec<_>, _>>()?;
    let paths = if program.as_bytes().contains(&b'/') {
      vec![args[0].clone()]
    } else {
      let path = std::env::var_os("PATH").unwrap_or_else(|| "/bin:/usr/bin".into());
      std::env::split_paths(&path)
        .map(|directory| CString::new(directory.join(program).as_os_str().as_bytes()))
        .collect::<Result<Vec<_>, _>>()?
    };
    Ok(Self { argv: args, paths })
  }

  pub fn spawn(
    &self,
    channel: RawFd,
    signals: &Signals,
    start_deadline: Instant,
    rules: Option<OwnedFd>,
  ) -> io::Result<Root> {
    let mut argv: Vec<_> = self.argv.iter().map(|arg| arg.as_ptr()).collect();
    argv.push(ptr::null());

    let mut descriptors = [-1; 2];
    // SAFETY: pipe2 initializes two exclusively owned descriptors on success.
    checked(unsafe { libc::pipe2(descriptors.as_mut_ptr(), libc::O_CLOEXEC | libc::O_NONBLOCK) })?;
    // SAFETY: successful pipe2 returned two independently owned descriptors.
    let (reader, writer) = unsafe { (fd::owned(descriptors[0])?, fd::owned(descriptors[1])?) };
    let reader = fd::above_stdio(reader)?;
    let writer = fd::above_stdio(writer)?;

    if Instant::now() >= start_deadline {
      return Err(io::Error::new(
        io::ErrorKind::TimedOut,
        "START deadline expired before fork",
      ));
    }
    // SAFETY: fork runs in this single-threaded helper. The child uses only
    // syscalls and prepared C strings until exec or _exit.
    let pid = unsafe { libc::fork() };
    if pid < 0 {
      return Err(io::Error::last_os_error());
    }
    if pid == 0 {
      unsafe {
        libc::close(reader.as_raw_fd());
        libc::close(channel);
        libc::close(signals.raw_fd());
        if let Some(set) = &rules {
          if let Err(record) = crate::landlock::restrict_child(set.as_raw_fd()) {
            fail_child(writer.as_raw_fd(), record);
          }
        }
        exec_payload(&self.paths, &argv, &signals.child_mask, writer.as_raw_fd());
      }
    }
    drop(writer);
    fd::close_stdio();
    Ok(Root {
      pid,
      exec_error: File::from(reader),
      status: None,
    })
  }
}

/// Post-fork child. The only possible writer of this nonblocking pipe sends one
/// atomic errno record. Successful exec closes the pipe automatically.
unsafe fn exec_payload(
  paths: &[CString],
  argv: &[*const libc::c_char],
  mask: &libc::sigset_t,
  error_fd: RawFd,
) -> ! {
  let mut error = libc::ENOENT;
  if libc::sigprocmask(libc::SIG_SETMASK, mask, ptr::null_mut()) == 0 {
    for path in paths {
      libc::execv(path.as_ptr(), argv.as_ptr());
      match *libc::__errno_location() {
        libc::ENOENT | libc::ENOTDIR => {}
        libc::EACCES => error = libc::EACCES,
        other => {
          error = other;
          break;
        }
      }
    }
  } else {
    error = *libc::__errno_location();
  }
  fail_child(error_fd, [0, error]);
}

unsafe fn fail_child(error_fd: RawFd, record: [i32; 2]) -> ! {
  let bytes = std::mem::transmute::<[i32; 2], [u8; 8]>(record);
  while libc::write(error_fd, bytes.as_ptr().cast(), bytes.len()) == -1
    && *libc::__errno_location() == libc::EINTR
  {}
  libc::_exit(127);
}

pub struct Root {
  pub pid: libc::pid_t,
  exec_error: File,
  status: Option<libc::c_int>,
}

#[derive(Clone, Copy)]
pub enum RootExit {
  ExitCode(i32),
  Signal(i32),
  ExecError(i32),
  SandboxError { stage: &'static str, value: i32 },
}

impl Serialize for RootExit {
  fn serialize<S: serde::Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
    use serde_json::json;
    match self {
      Self::ExitCode(code) => json!({"kind":"exitCode","value":code}),
      Self::Signal(signal) => json!({"kind":"signal","value":signal}),
      Self::ExecError(errno) => json!({"kind":"execError","value":errno}),
      Self::SandboxError { stage, value } => {
        json!({"kind":"sandboxError","stage":stage,"value":value})
      }
    }
    .serialize(serializer)
  }
}

impl Root {
  pub fn exited(&self) -> bool {
    self.status.is_some()
  }

  fn record_wait_status(&mut self, pid: libc::pid_t, status: libc::c_int) {
    // The numeric PID may be reused after we reap the root.
    if self.status.is_none()
      && pid == self.pid
      && (libc::WIFEXITED(status) || libc::WIFSIGNALED(status))
    {
      self.status = Some(status);
    }
  }

  pub fn outcome(&mut self) -> io::Result<RootExit> {
    let status = self
      .status
      .ok_or_else(|| io::Error::other("root status was not reaped"))?;
    let mut errno = [0; 8];
    loop {
      match self.exec_error.read(&mut errno) {
        Ok(0) if libc::WIFEXITED(status) => {
          return Ok(RootExit::ExitCode(libc::WEXITSTATUS(status)))
        }
        Ok(0) => return Ok(RootExit::Signal(libc::WTERMSIG(status))),
        Ok(8) => {
          let code = i32::from_ne_bytes(errno[4..].try_into().unwrap());
          return Ok(match i32::from_ne_bytes(errno[..4].try_into().unwrap()) {
            0 => RootExit::ExecError(code),
            1 => RootExit::SandboxError {
              stage: "noNewPrivs",
              value: code,
            },
            2 => RootExit::SandboxError {
              stage: "restrict",
              value: code,
            },
            _ => return Err(io::Error::other("invalid exec stage")),
          });
        }
        Ok(_) => return Err(io::Error::other("truncated exec error record")),
        Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
        Err(error) => return Err(error),
      }
    }
  }
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Reap {
  Empty,
  Pending,
  Batch,
}

pub fn reap(mut root: Option<&mut Root>) -> io::Result<Reap> {
  for _ in 0..REAP_BATCH {
    let mut status = 0;
    // SAFETY: -1 selects only children of this private subreaper. Wait
    // on all clone/ordinary children in the one thread that can reap them.
    let child = unsafe { libc::waitpid(-1, &mut status, libc::WNOHANG | libc::__WALL) };
    match child {
      1.. => {
        if let Some(root) = root.as_deref_mut() {
          root.record_wait_status(child, status);
        }
      }
      0 => return Ok(Reap::Pending),
      _ => {
        let error = io::Error::last_os_error();
        match error.raw_os_error() {
          Some(libc::ECHILD) => return Ok(Reap::Empty),
          Some(libc::EINTR) => continue,
          _ => return Err(error),
        }
      }
    }
  }
  Ok(Reap::Batch)
}

pub fn signal_children(signal: libc::c_int, deadline: Instant) -> io::Result<()> {
  let mut file = File::open(CHILDREN)?;
  let mut bytes = [0; 4096];
  let mut pid: libc::pid_t = 0;
  let mut failure = None;
  while Instant::now() < deadline {
    match file.read(&mut bytes) {
      Ok(0) => {
        if pid != 0 {
          signal_child(pid, signal, deadline)?;
        }
        return failure.map_or(Ok(()), Err);
      }
      Ok(count) => {
        for &byte in &bytes[..count] {
          if byte.is_ascii_digit() {
            pid = pid
              .checked_mul(10)
              .and_then(|pid| pid.checked_add(i32::from(byte - b'0')))
              .ok_or_else(|| io::Error::other("invalid PID in procfs children list"))?;
          } else if byte.is_ascii_whitespace() {
            if pid != 0 {
              if let Err(error) = signal_child(pid, signal, deadline) {
                failure.get_or_insert(error);
              }
              pid = 0;
            }
          } else {
            return Err(io::Error::other("invalid procfs children list"));
          }
        }
      }
      Err(error) if error.kind() == io::ErrorKind::Interrupted => {}
      Err(error) => return Err(error),
    }
  }
  Err(io::Error::new(
    io::ErrorKind::TimedOut,
    "child enumeration deadline exceeded",
  ))
}

fn signal_child(pid: libc::pid_t, signal: libc::c_int, deadline: Instant) -> io::Result<()> {
  if pid <= 1 {
    return Err(io::Error::other("invalid child PID"));
  }
  while Instant::now() < deadline {
    let mut info = std::mem::MaybeUninit::<libc::siginfo_t>::zeroed();
    // SAFETY: waitid with P_PID and WNOWAIT checks a specific waitable child
    // without reaping it. No other thread can reap it before the following
    // kill, so the verified PID cannot be reused in between.
    let result = unsafe {
      libc::waitid(
        libc::P_PID,
        pid as libc::id_t,
        info.as_mut_ptr(),
        libc::WEXITED | libc::WNOHANG | libc::WNOWAIT | libc::__WALL,
      )
    };
    if result == 0 {
      if unsafe { info.assume_init().si_pid() } != 0 {
        return Ok(()); // Already a zombie. The next reap pass consumes it.
      }
      if unsafe { libc::kill(pid, signal) } == 0 {
        return Ok(());
      }
      let error = io::Error::last_os_error();
      return if error.raw_os_error() == Some(libc::ESRCH) {
        Ok(())
      } else {
        Err(error)
      };
    }
    let error = io::Error::last_os_error();
    match error.raw_os_error() {
      Some(libc::ECHILD | libc::ESRCH) => return Ok(()),
      Some(libc::EINTR) => continue,
      _ => return Err(error),
    }
  }
  Err(io::Error::new(
    io::ErrorKind::TimedOut,
    "child signal deadline exceeded",
  ))
}

fn checked(result: libc::c_int) -> io::Result<()> {
  if result == 0 {
    Ok(())
  } else {
    Err(io::Error::last_os_error())
  }
}

#[cfg(test)]
mod tests {
  use super::*;
  use std::io::Write;
  use std::process::{Command, Stdio};
  use std::sync::Mutex;
  use std::thread;
  use std::time::Duration;

  // These in-process fixtures use waitpid(-1) or fork, so only one test here
  // can own live children at a time.
  static CHILDREN: Mutex<()> = Mutex::new(());

  #[test]
  fn non_sigchld_clone_child_keeps_reap_pending_until_exit() {
    let _guard = CHILDREN.lock().unwrap();
    extern "C" fn hold_clone(_: *mut libc::c_void) -> libc::c_int {
      loop {
        // This clone never shares resources with the test process and exits
        // only when the owning test signals it.
        unsafe { libc::pause() };
      }
    }

    let mut stack = [0_u128; 4096];
    // SAFETY: the aligned stack remains valid, and zero clone flags select an
    // independent process without an exit signal. The callback never unwinds.
    let pid = unsafe {
      libc::clone(
        hold_clone,
        stack.as_mut_ptr().add(stack.len()).cast(),
        0,
        ptr::null_mut(),
      )
    };
    assert!(pid > 0, "could not clone: {}", io::Error::last_os_error());
    let while_live = reap(None);
    // SAFETY: this live PID was returned by clone and has not been reaped.
    let kill = unsafe { libc::kill(pid, libc::SIGKILL) };
    let deadline = Instant::now() + Duration::from_secs(2);
    let mut result = reap(None);
    while matches!(result, Ok(Reap::Pending | Reap::Batch)) && Instant::now() < deadline {
      thread::sleep(Duration::from_millis(5));
      result = reap(None);
    }
    let mut status = 0;
    // Clean up explicitly even if the implementation under test ignored the clone.
    let leftover = unsafe { libc::waitpid(pid, &mut status, libc::__WALL) };
    assert_eq!(kill, 0);
    assert!(matches!(while_live, Ok(Reap::Pending)));
    assert!(matches!(result, Ok(Reap::Empty)));
    assert_eq!(
      leftover, -1,
      "the supervisor reap must have collected the clone"
    );
  }

  #[test]
  fn verified_signal_does_not_touch_a_pid_owned_by_a_sibling() {
    let _guard = CHILDREN.lock().unwrap();
    let mut sibling = Command::new("/bin/bash")
      .args(["-c", "read -t 5 -r line && test \"$line\" = finish"])
      .stdin(Stdio::piped())
      .spawn()
      .unwrap();
    // SAFETY: the checker performs only the waitid and signal operations
    // exercised by signal_child, then exits without running inherited destructors.
    let checker = unsafe { libc::fork() };
    if checker == 0 {
      let result = signal_child(
        sibling.id() as i32,
        libc::SIGKILL,
        Instant::now() + Duration::from_secs(1),
      );
      unsafe { libc::_exit(i32::from(result.is_err())) };
    }
    let mut status = 0;
    let waited = if checker > 0 {
      unsafe { libc::waitpid(checker, &mut status, 0) }
    } else {
      -1
    };
    let sent = sibling.stdin.take().unwrap().write_all(b"finish\n");
    let exit = sibling.wait().unwrap();
    assert!(checker > 0);
    assert_eq!(waited, checker);
    assert_eq!(status, 0);
    assert!(
      sent.is_ok() && exit.success(),
      "the verified signal reached a foreign PID"
    );
  }

  #[test]
  fn root_wait_status_survives_pid_reuse_during_cleanup() {
    let mut root = Root {
      pid: 432,
      exec_error: File::open("/dev/null").unwrap(),
      status: None,
    };
    root.record_wait_status(432, 37 << 8);
    root.record_wait_status(432, 21 << 8);
    assert!(matches!(root.outcome().unwrap(), RootExit::ExitCode(37)));
  }
}
