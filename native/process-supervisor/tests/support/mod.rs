// Copyright (c) 2026 The Open Engine Company. See LICENSE-zeroshot.
#![allow(dead_code)]

use serde_json::{json, Value};
use std::fs;
use std::io::{BufRead, BufReader, Write};
use std::os::unix::fs::PermissionsExt;
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, ExitStatus, Stdio};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::thread;
use std::time::{Duration, Instant};

pub const TICKET: &str = "ddefa062-f9d2-48d0-b375-6df5816f2c7a";
pub const NONCE: &str = "bdcc9096d8fa8aac37427ed558d1bd02";
const TIMEOUT: Duration = Duration::from_secs(8);
static NEXT_DIR: AtomicUsize = AtomicUsize::new(0);

pub struct Launch {
  pub owner: Option<BufReader<UnixStream>>,
  pub helper: Child,
  pub directory: PathBuf,
}

impl Launch {
  pub fn spawn(argv: &[&str]) -> Self {
    Self::spawn_with(argv, |_| {})
  }

  pub fn spawn_with(argv: &[&str], setup: impl FnOnce(&mut Command)) -> Self {
    let directory = std::env::temp_dir().join(format!(
      "hgsdlc-supervisor-{}-{}",
      std::process::id(),
      NEXT_DIR.fetch_add(1, Ordering::Relaxed)
    ));
    fs::DirBuilder::new().create(&directory).unwrap();
    fs::set_permissions(&directory, fs::Permissions::from_mode(0o700)).unwrap();
    let socket = directory.join("control.sock");
    let listener = UnixListener::bind(&socket).unwrap();
    listener.set_nonblocking(true).unwrap();
    let mut command = binary();
    command
      .args(["run", "--ticket", TICKET, "--control"])
      .arg(socket)
      .arg("--")
      .args(argv)
      .env("HGSDLC_SUPERVISOR_NONCE", NONCE)
      .current_dir(&directory)
      .stdin(Stdio::null())
      .stdout(Stdio::null())
      .stderr(Stdio::null());
    setup(&mut command);
    let mut launch = Self {
      helper: command.spawn().unwrap(),
      directory,
      owner: None,
    };
    let deadline = Instant::now() + TIMEOUT;
    loop {
      match listener.accept() {
        Ok((stream, _)) => {
          stream.set_read_timeout(Some(TIMEOUT)).unwrap();
          launch.owner = Some(BufReader::new(stream));
          return launch;
        }
        Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
          assert_eq!(
            launch.helper.try_wait().unwrap(),
            None,
            "helper exited before connecting"
          );
          assert!(Instant::now() < deadline, "helper did not connect");
          thread::sleep(Duration::from_millis(5));
        }
        Err(error) => panic!("accept failed: {error}"),
      }
    }
  }

  pub fn receive(&mut self, kind: &str) -> Value {
    let mut line = String::new();
    self.owner.as_mut().unwrap().read_line(&mut line).unwrap();
    assert!(!line.is_empty(), "helper closed the socket before {kind}");
    let frame: Value = serde_json::from_str(&line).unwrap();
    assert_eq!(frame["type"], kind, "{frame}");
    assert_eq!(frame["v"], 2);
    assert_eq!(frame["ticket"], TICKET);
    assert_eq!(frame["nonce"], NONCE);
    frame
  }

  pub fn ready(&mut self) {
    let hello = self.receive("HELLO");
    assert_eq!(hello["pid"], self.helper.id());
    self.receive("READY");
  }

  pub fn send(&mut self, kind: &str) {
    self.write(&request(kind));
  }

  pub fn write(&mut self, bytes: &[u8]) {
    self
      .owner
      .as_mut()
      .unwrap()
      .get_mut()
      .write_all(bytes)
      .unwrap();
  }

  pub fn start(&mut self) {
    self.send("START");
    assert!(self.receive("STARTED")["rootPid"].as_i64().unwrap() > 1);
  }

  pub fn confirmed(&mut self, reason: &str) -> Value {
    let frame = self.receive("EXIT_CONFIRMED");
    assert_eq!(frame["allChildrenReaped"], true);
    assert_eq!(frame["reason"], reason);
    assert!(self.wait().success());
    frame["rootExit"].clone()
  }

  pub fn wait(&mut self) -> ExitStatus {
    let deadline = Instant::now() + TIMEOUT;
    loop {
      if let Some(status) = self.helper.try_wait().unwrap() {
        return status;
      }
      assert!(Instant::now() < deadline, "helper did not exit");
      thread::sleep(Duration::from_millis(5));
    }
  }

  pub fn pid_from(&self, file: &str) -> i32 {
    wait_for(&self.directory.join(file)).trim().parse().unwrap()
  }
}

impl Drop for Launch {
  fn drop(&mut self) {
    self.owner.take();
    let deadline = Instant::now() + TIMEOUT;
    loop {
      if let Ok(Some(_)) = self.helper.try_wait() {
        break;
      }
      if Instant::now() >= deadline {
        let _ = self.helper.kill();
        let _ = self.helper.wait();
        break;
      }
      thread::sleep(Duration::from_millis(5));
    }
    let _ = fs::remove_dir_all(&self.directory);
  }
}

pub struct ResumeHelper(i32);

impl Drop for ResumeHelper {
  fn drop(&mut self) {
    // All callers still own the suspended helper and resume it before waiting.
    unsafe { libc::kill(self.0, libc::SIGCONT) };
  }
}

pub fn suspend_helper(child: &Child) -> ResumeHelper {
  let pid = child.id() as i32;
  // This is the direct, live helper of the current test.
  assert_eq!(unsafe { libc::kill(pid, libc::SIGSTOP) }, 0);
  let resume = ResumeHelper(pid);
  let status = format!("/proc/{pid}/status");
  let deadline = Instant::now() + TIMEOUT;
  while !fs::read_to_string(&status)
    .unwrap()
    .lines()
    .any(|line| line.starts_with("State:\tT"))
  {
    assert!(Instant::now() < deadline, "helper did not stop");
    thread::sleep(Duration::from_millis(5));
  }
  resume
}

pub fn binary() -> Command {
  Command::new(env!("CARGO_BIN_EXE_hgsdlc-process-supervisor"))
}

pub fn request(kind: &str) -> Vec<u8> {
  let mut request = json!({
      "v": 2, "type": kind, "ticket": TICKET, "nonce": NONCE
  });
  if kind == "START" {
    request["sandbox"] = json!({"mode":"off"});
  }
  let mut frame = serde_json::to_vec(&request).unwrap();
  frame.push(b'\n');
  frame
}

pub fn wait_for(path: &Path) -> String {
  let deadline = Instant::now() + TIMEOUT;
  loop {
    if let Ok(text) = fs::read_to_string(path) {
      if text.ends_with('\n') {
        return text;
      }
    }
    assert!(
      Instant::now() < deadline,
      "{} never written",
      path.display()
    );
    thread::sleep(Duration::from_millis(5));
  }
}

pub fn assert_reaped(pid: i32) {
  assert!(
    !Path::new(&format!("/proc/{pid}")).exists(),
    "PID {pid} still exists"
  );
}
