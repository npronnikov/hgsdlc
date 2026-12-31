use crate::fd;
use crate::linux::{self, Reap};
use crate::protocol::{peer_credentials, Identity, MAX_FRAME, VERSION};
use crate::supervisor::{GIT_SSH_DIR_ENV, NONCE_ENV};
use serde_json::{json, Value};
use std::ffi::{CString, OsString};
use std::fmt::Write as _;
use std::fs::{self, File};
use std::io::{self, BufRead, BufReader, Read, Write};
use std::os::fd::{AsRawFd, RawFd};
use std::os::unix::ffi::{OsStrExt, OsStringExt};
use std::os::unix::fs::MetadataExt;
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::PathBuf;
use std::process::{Child, ChildStdin, ChildStdout, Command, Stdio};
use std::thread;
use std::time::{Duration, Instant};

const CHECK_BUDGET: Duration = Duration::from_millis(2500);
// Leave time for the owner to collect the result before its four-second timeout.
const TOTAL_BUDGET: Duration = Duration::from_millis(3500);
const REAP_INTERVAL: Duration = Duration::from_millis(5);
const CHECK_DIRECTORY_ENV: &str = "HGSDLC_SUPERVISOR_CHECK_DIRECTORY";

pub fn run(landlock: bool) -> io::Result<()> {
  let started = Instant::now();
  if std::process::id() <= 1 {
    return Err(io::Error::other("self-check must run as a child process"));
  }
  fd::close_inherited()?;
  linux::reset_signal(libc::SIGCHLD)?;
  // If a helper fails, retain responsibility for any probe it leaves behind.
  linux::enable_subreaper()?;
  let mut directory = ProbeDirectory::open()?;
  let mut helpers = Vec::with_capacity(2);
  let deadline = started + CHECK_BUDGET;
  let result =
    check(&mut helpers, &directory, landlock, deadline).and_then(|_| reap_until(deadline));
  if let Err(failure) = result {
    if let Err(cleanup) = abort_probes(&mut helpers, started + TOTAL_BUDGET) {
      return Err(io::Error::other(format!(
        "{failure}; cleaning up probes: {cleanup}"
      )));
    }
    return Err(failure);
  }
  directory.remove()
}

fn check(
  helpers: &mut Vec<Child>,
  directory: &ProbeDirectory,
  landlock: bool,
  deadline: Instant,
) -> io::Result<()> {
  let mut first = Probe::launch(helpers, directory.path.join("a"), deadline, landlock)?;
  first.echo(*b"first")?;
  if landlock {
    if fs::read(directory.path.join("workspace/own"))? != b"ok\n" {
      return Err(io::Error::other("probe did not write in workspace"));
    }
    fs::remove_file(directory.path.join("workspace/own"))?;
    fs::remove_file(directory.path.join("denied"))?;
    fs::remove_dir(directory.path.join("workspace"))?;
    fs::remove_dir(directory.path.join("state"))?;
  }

  let mut second = Probe::launch(helpers, directory.path.join("b"), deadline, false)?;
  second.echo(*b"second")?;
  first.stop(&mut helpers[0])?;
  second.echo(*b"still running")?;
  second.stop(&mut helpers[1])
}

struct Probe {
  owner: BufReader<Until<UnixStream>>,
  input: Until<ChildStdin>,
  output: Until<ChildStdout>,
  identity: Identity,
  deadline: Instant,
}

impl Probe {
  fn launch(
    helpers: &mut Vec<Child>,
    socket_path: PathBuf,
    deadline: Instant,
    landlock: bool,
  ) -> io::Result<Self> {
    let identity = probe_identity()?;
    let (mut socket, listener) = ProbeSocket::bind(socket_path)
      .map_err(|error| io::Error::other(format!("binding control socket: {error}")))?;
    let mut command = Command::new("/proc/self/exe");
    let base = socket.path.parent().unwrap();
    let workspace = base.join("workspace");
    let state = base.join("state");
    let denied = base.join("denied");
    if landlock {
      fs::create_dir(&workspace)?;
      fs::create_dir(&state)?;
      fs::write(&denied, b"x")?;
      command.current_dir(&workspace);
    }
    command
      .args(["run", "--ticket", &identity.ticket, "--control"])
      .arg(&socket.path);
    if landlock {
      command
        .args([
          "--",
          "/bin/sh",
          "-c",
          r#"
          set -eu
          test -s "$1"
          if ( : < "$1" ) 2>/dev/null; then exit 90; fi
          if test -n "$2"; then
            : < "$2/id_ed25519"
            : < "$2/known_hosts"
          fi
          echo ok > own
          read -r line < own
          test "$line" = ok
          exec /bin/cat
        "#,
          "probe",
        ])
        .arg(&denied)
        .arg(std::env::var_os(GIT_SSH_DIR_ENV).unwrap_or_default());
    } else {
      command.env_remove(GIT_SSH_DIR_ENV).args(["--", "/bin/cat"]);
    }
    let child = command
      .env(NONCE_ENV, &identity.nonce)
      .stdin(Stdio::piped())
      .stdout(Stdio::piped())
      .stderr(Stdio::null())
      .spawn()
      .map_err(|error| io::Error::other(format!("launching probe supervisor: {error}")))?;
    helpers.push(child);
    let helper = helpers.last_mut().expect("just spawned a helper");
    wait_ready(listener.as_raw_fd(), libc::POLLIN, deadline)
      .map_err(|error| io::Error::other(format!("connecting to control socket: {error}")))?;
    let (stream, _) = listener.accept()?;
    socket.remove()?;
    let peer = peer_credentials(stream.as_raw_fd())?;
    // SAFETY: geteuid reads the effective UID of the current process.
    if u32::try_from(peer.pid).ok() != Some(helper.id()) || peer.uid != unsafe { libc::geteuid() } {
      return Err(io::Error::other("unexpected control socket peer"));
    }

    let mut probe = Self {
      owner: BufReader::new(Until(stream, deadline)),
      input: Until(helper.stdin.take().expect("piped probe stdin"), deadline),
      output: Until(helper.stdout.take().expect("piped probe stdout"), deadline),
      identity,
      deadline,
    };
    if probe.receive("HELLO")?["pid"] != helper.id() {
      return Err(io::Error::other("unexpected probe supervisor PID"));
    }
    probe.receive("READY")?;
    let sandbox = if landlock {
      json!({"mode":"landlock","workspace":workspace,"state":state,"agent":true,"readOnlyRoots":[]})
    } else {
      json!({"mode":"off"})
    };
    probe.send("START", sandbox)?;
    let root_pid = probe.receive("STARTED")?["rootPid"]
      .as_i64()
      .and_then(|pid| libc::pid_t::try_from(pid).ok());
    if !root_pid.is_some_and(|pid| pid > 1 && pid as u32 != helper.id()) {
      return Err(io::Error::other("invalid probe payload PID"));
    }
    Ok(probe)
  }

  fn echo<const N: usize>(&mut self, message: [u8; N]) -> io::Result<()> {
    // STARTED only proves fork. Require bytes from the exec'd program itself.
    self.input.write_all(&message)?;
    let mut echoed = [0; N];
    self
      .output
      .read_exact(&mut echoed)
      .map_err(|error| io::Error::other(format!("reading exec probe response: {error}")))?;
    if message != echoed {
      return Err(io::Error::other("unexpected exec probe response"));
    }
    Ok(())
  }

  fn stop(&mut self, helper: &mut Child) -> io::Result<()> {
    self
      .stop_and_wait(helper)
      .map_err(|error| io::Error::other(format!("confirming probe Stop: {error}")))
  }

  fn stop_and_wait(&mut self, helper: &mut Child) -> io::Result<()> {
    self.send("STOP", Value::Null)?;
    let result = self.receive("EXIT_CONFIRMED")?;
    let root = &result["rootExit"];
    let signal = root["value"]
      .as_i64()
      .and_then(|value| libc::c_int::try_from(value).ok());
    if result["reason"] != "STOP_REQUESTED"
      || result["allChildrenReaped"] != true
      || root["kind"] != "signal"
      || !matches!(signal, Some(libc::SIGTERM | libc::SIGKILL))
    {
      return Err(io::Error::other("invalid probe exit evidence"));
    }
    while Instant::now() < self.deadline {
      if let Some(status) = helper.try_wait()? {
        if !status.success() {
          return Err(io::Error::other(format!(
            "probe supervisor exited with {status}"
          )));
        }
        // Cat is still held by stdin until here. EOF independently confirms its output is closed.
        if self.output.read(&mut [0])? != 0 {
          return Err(io::Error::other("unexpected output from stopped probe"));
        }
        return Ok(());
      }
      thread::sleep(REAP_INTERVAL);
    }
    Err(io::Error::new(
      io::ErrorKind::TimedOut,
      "waiting for probe supervisor exit",
    ))
  }

  fn send(&mut self, kind: &str, sandbox: Value) -> io::Result<()> {
    let mut request = json!({
      "v": VERSION, "ticket": self.identity.ticket, "nonce": self.identity.nonce, "type": kind,
    });
    if kind == "START" {
      request["sandbox"] = sandbox;
    }
    let mut frame = serde_json::to_vec(&request)?;
    frame.push(b'\n');
    self.owner.get_mut().write_all(&frame)
  }

  fn receive(&mut self, expected: &str) -> io::Result<Value> {
    let mut bytes = Vec::new();
    self
      .owner
      .by_ref()
      .take(MAX_FRAME as u64)
      .read_until(b'\n', &mut bytes)?;
    if bytes.last() != Some(&b'\n') {
      return Err(io::Error::other(format!(
        "missing complete {expected} frame"
      )));
    }
    let frame: Value = serde_json::from_slice(&bytes)?;
    if frame["v"] != VERSION
      || frame["ticket"] != self.identity.ticket
      || frame["nonce"] != self.identity.nonce
    {
      return Err(io::Error::other("invalid probe control identity"));
    }
    if frame["type"] == "ERROR" {
      return Err(io::Error::other(
        frame["message"].as_str().unwrap_or("supervisor error"),
      ));
    }
    if frame["type"] != expected {
      return Err(io::Error::other(format!("expected {expected} frame")));
    }
    Ok(frame)
  }
}

struct ProbeSocket {
  path: PathBuf,
  bound: bool,
}

impl ProbeSocket {
  fn bind(path: PathBuf) -> io::Result<(Self, UnixListener)> {
    let listener = UnixListener::bind(&path)?;
    let socket = Self { path, bound: true };
    listener.set_nonblocking(true)?;
    Ok((socket, listener))
  }

  fn remove(&mut self) -> io::Result<()> {
    fs::remove_file(&self.path)
      .map_err(|error| io::Error::other(format!("removing control socket: {error}")))?;
    self.bound = false;
    Ok(())
  }
}

impl Drop for ProbeSocket {
  fn drop(&mut self) {
    if self.bound {
      let _ = self.remove();
    }
  }
}

struct ProbeDirectory {
  path: PathBuf,
  created: bool,
}

impl ProbeDirectory {
  fn open() -> io::Result<Self> {
    if let Some(path) = std::env::var_os(CHECK_DIRECTORY_ENV) {
      let path = PathBuf::from(path);
      if !path.is_absolute() {
        return Err(io::Error::other("probe directory must be absolute"));
      }
      let meta = fs::symlink_metadata(&path)?;
      // SAFETY: geteuid reads the effective UID of the current process.
      if !meta.is_dir() || meta.uid() != unsafe { libc::geteuid() } || meta.mode() & 0o777 != 0o700
      {
        return Err(io::Error::other(
          "probe directory must be owned by this UID with mode 0700",
        ));
      }
      if fs::read_dir(&path)?.next().is_some() {
        return Err(io::Error::other("probe directory must be empty"));
      }
      return Ok(Self {
        path,
        created: false,
      });
    }

    let template = fs::canonicalize(std::env::temp_dir())?.join("hgsdlc-ps-XXXXXX");
    let mut path = CString::new(template.as_os_str().as_bytes())?.into_bytes_with_nul();
    // SAFETY: path is a writable NUL-terminated mkdtemp template for a private directory.
    if unsafe { libc::mkdtemp(path.as_mut_ptr().cast()) }.is_null() {
      return Err(io::Error::last_os_error());
    }
    path.pop();
    Ok(Self {
      path: PathBuf::from(OsString::from_vec(path)),
      created: true,
    })
  }

  fn remove(&mut self) -> io::Result<()> {
    if self.created {
      fs::remove_dir(&self.path)
        .map_err(|error| io::Error::other(format!("removing probe directory: {error}")))?;
      self.created = false;
    }
    Ok(())
  }
}

impl Drop for ProbeDirectory {
  fn drop(&mut self) {
    let _ = self.remove();
  }
}

fn probe_identity() -> io::Result<Identity> {
  let mut bytes = [0; 32];
  File::open("/dev/urandom")?.read_exact(&mut bytes)?;
  let hex = |bytes: &[u8]| {
    let mut encoded = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
      write!(encoded, "{byte:02x}").expect("writing to a string cannot fail");
    }
    encoded
  };
  let id = hex(&bytes[..16]);
  let ticket = format!(
    "{}-{}-{}-{}-{}",
    &id[..8],
    &id[8..12],
    &id[12..16],
    &id[16..20],
    &id[20..]
  );
  Ok(Identity {
    ticket,
    nonce: hex(&bytes[16..]),
  })
}

struct Until<T>(T, Instant);

impl<T: AsRawFd + Read> Read for Until<T> {
  fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
    wait_ready(self.0.as_raw_fd(), libc::POLLIN, self.1)?;
    self.0.read(buffer)
  }
}

impl<T: AsRawFd + Write> Write for Until<T> {
  fn write(&mut self, buffer: &[u8]) -> io::Result<usize> {
    wait_ready(self.0.as_raw_fd(), libc::POLLOUT, self.1)?;
    self.0.write(buffer)
  }

  fn flush(&mut self) -> io::Result<()> {
    self.0.flush()
  }
}

fn wait_ready(fd: RawFd, events: libc::c_short, deadline: Instant) -> io::Result<()> {
  let mut descriptor = [libc::pollfd {
    fd,
    events,
    revents: 0,
  }];
  if Instant::now() < deadline && linux::poll(&mut descriptor, deadline)? {
    return Ok(());
  }
  Err(io::Error::new(
    io::ErrorKind::TimedOut,
    "timed out waiting for probe I/O",
  ))
}

fn abort_probes(helpers: &mut [Child], deadline: Instant) -> io::Result<()> {
  // Probe objects have already dropped their owner sockets and pipes.
  // Close any pipes left from a helper that failed during launch as well.
  for helper in helpers.iter_mut() {
    drop(helper.stdin.take());
    drop(helper.stdout.take());
  }
  let graceful = deadline - Duration::from_millis(250);
  if reap_until(graceful).is_ok() {
    return Ok(());
  }
  // Closing stdin does not wake a suspended probe. Only this self-check's helpers
  // and their adopted descendants are children of its dedicated subreaper.
  let mut signal_error = None;
  while Instant::now() < deadline {
    if let Err(error) = linux::signal_children(libc::SIGKILL, deadline) {
      signal_error = Some(error);
    }
    if linux::reap(None)? == Reap::Empty {
      return Ok(());
    }
    thread::sleep(REAP_INTERVAL);
  }
  Err(signal_error.unwrap_or_else(probe_exit_timeout))
}

fn reap_until(deadline: Instant) -> io::Result<()> {
  while Instant::now() < deadline {
    if linux::reap(None)? == Reap::Empty {
      return Ok(());
    }
    thread::sleep(REAP_INTERVAL);
  }
  Err(probe_exit_timeout())
}

fn probe_exit_timeout() -> io::Error {
  io::Error::new(io::ErrorKind::TimedOut, "probe descendants did not exit")
}
