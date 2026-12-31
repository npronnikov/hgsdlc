// Copyright (c) 2026 The Open Engine Company. See LICENSE-zeroshot.

use crate::fd;
use crate::linux::{self, Payload, Reap, Root, RootExit, Signals};
use crate::protocol::{Channel, Commands, Identity, Message};
use std::ffi::{OsStr, OsString};
use std::io;
use std::path::Path;
use std::process::ExitCode;
use std::time::{Duration, Instant};

pub(crate) const NONCE_ENV: &str = "HGSDLC_SUPERVISOR_NONCE";
pub(crate) const GIT_SSH_DIR_ENV: &str = "HGSDLC_WORKER_GIT_SSH_DIR";
const START_TIMEOUT: Duration = Duration::from_secs(10);
const TERM_GRACE: Duration = Duration::from_secs(2);
const CLEANUP_TIMEOUT: Duration = Duration::from_secs(5);
const CLEANUP_INTERVAL: Duration = Duration::from_millis(20);
const RUN_INTERVAL: Duration = Duration::from_millis(250);

pub fn run(ticket: &OsStr, socket: &OsStr, argv: &[OsString]) -> ExitCode {
  let Some(identity) = identity(ticket) else {
    return ExitCode::from(2);
  };
  if std::process::id() <= 1 || fd::close_inherited().is_err() {
    return ExitCode::FAILURE;
  }
  // Acquire the signal FD before connecting so owner signals cannot interrupt
  // an admitted launch. A failed bootstrap can still report on the channel.
  let signals = Signals::install();
  let Ok(channel) = Channel::connect(Path::new(socket), identity) else {
    return ExitCode::FAILURE;
  };
  let signals = match signals {
    Ok(signals) => signals,
    Err(error) => {
      report(&channel, &error);
      return ExitCode::FAILURE;
    }
  };
  let mut supervisor = Supervisor {
    channel: Some(channel),
    signals,
    permissions: None,
    root: None,
  };
  match supervisor.launch(argv) {
    Ok(()) => ExitCode::SUCCESS,
    Err(error) => {
      if let Some(channel) = &supervisor.channel {
        report(channel, &error);
      }
      ExitCode::FAILURE
    }
  }
}

fn identity(ticket: &OsStr) -> Option<Identity> {
  let ticket = ticket.to_str()?;
  if ticket.len() != 36
    || !ticket.bytes().enumerate().all(|(index, byte)| {
      if matches!(index, 8 | 13 | 18 | 23) {
        byte == b'-'
      } else {
        byte.is_ascii_hexdigit()
      }
    })
  {
    return None;
  }
  let nonce = std::env::var(NONCE_ENV).ok()?;
  if nonce.len() != 32 || !nonce.bytes().all(|byte| byte.is_ascii_hexdigit()) {
    return None;
  }
  // The control nonce belongs to the helper. It is not part of the payload environment.
  std::env::remove_var(NONCE_ENV);
  Some(Identity {
    ticket: ticket.to_owned(),
    nonce,
  })
}

fn report(channel: &Channel, error: &io::Error) {
  // All errors are diagnostic only. Failure to report cannot turn an error into evidence.
  let mut text = error.to_string();
  if text.len() > 512 {
    let boundary = text
      .char_indices()
      .map(|(index, _)| index)
      .take_while(|&index| index <= 512)
      .last()
      .unwrap_or(0);
    text.truncate(boundary);
  }
  let _ = channel.send(Message::Error { message: &text });
}

struct Supervisor {
  channel: Option<Channel>,
  signals: Signals,
  permissions: Option<std::os::fd::OwnedFd>,
  root: Option<Root>,
}

#[derive(Clone, Copy)]
enum Reason {
  NeverStarted,
  RootExited,
  StopRequested,
  Signal,
}

impl Reason {
  fn wire(self, outcome: Option<RootExit>) -> &'static str {
    match (self, outcome) {
      (Self::NeverStarted, _) => "NEVER_STARTED",
      (Self::RootExited, Some(RootExit::ExecError(_))) => "EXEC_FAILED",
      (Self::RootExited, Some(RootExit::SandboxError { .. })) => "SANDBOX_FAILED",
      (Self::RootExited, _) => "ROOT_EXITED",
      (Self::StopRequested, _) => "STOP_REQUESTED",
      (Self::Signal, _) => "SIGNAL",
    }
  }
}

enum Finish {
  Confirm(Reason),
  OwnerLost,
  Error(io::Error),
}

impl Supervisor {
  fn launch(&mut self, argv: &[OsString]) -> io::Result<()> {
    self.send(Message::Hello {
      pid: std::process::id(),
    })?;
    linux::enable_subreaper()?;
    let payload = Payload::new(argv)?;
    self.send(Message::Ready)?;
    let start_deadline = Instant::now() + START_TIMEOUT;

    if let Some(finish) = self.admission(start_deadline)? {
      fd::close_stdio();
      return self.clean(finish);
    }
    let channel = self.channel.as_ref().ok_or_else(owner_lost)?;
    self.root = Some(payload.spawn(
      channel.raw_fd(),
      &self.signals,
      start_deadline,
      self.permissions.take(),
    )?);
    let root_pid = self.root.as_ref().unwrap().pid;

    // Once the PID is recorded, all paths go through cleanup, including
    // a write failure when the owner might have missed STARTED.
    let finish = if self.send(Message::Started { root_pid }).is_err() {
      self.channel.take();
      Finish::OwnerLost
    } else {
      self.running()
    };
    self.clean(finish)
  }

  fn admission(&mut self, deadline: Instant) -> io::Result<Option<Finish>> {
    while Instant::now() < deadline {
      let (commands, stop_signal) = self.events(deadline, true)?;
      if self.channel.is_none() {
        return Ok(Some(Finish::OwnerLost));
      }
      if commands.stop || stop_signal {
        return Ok(Some(Finish::Confirm(Reason::NeverStarted)));
      }
      if let Some(policy) = commands.start {
        let ssh_dir = std::env::var_os(GIT_SSH_DIR_ENV).filter(|dir| !dir.is_empty());
        std::env::remove_var(GIT_SSH_DIR_ENV);
        self.permissions = policy.prepare(ssh_dir.as_deref().map(Path::new))?;
        if Instant::now() >= deadline {
          break;
        }
        // Pick up STOP/EOF/signals that became visible while parsing START.
        let (commands, stop_signal) = self.events(Instant::now(), false)?;
        if self.channel.is_none() {
          return Ok(Some(Finish::OwnerLost));
        }
        if commands.stop || stop_signal {
          return Ok(Some(Finish::Confirm(Reason::NeverStarted)));
        }
        if Instant::now() >= deadline {
          break;
        }
        return Ok(None);
      }
    }
    Err(io::Error::new(
      io::ErrorKind::TimedOut,
      "no START or STOP after READY",
    ))
  }

  fn running(&mut self) -> Finish {
    let mut next_wait = RUN_INTERVAL;
    loop {
      let (commands, stop_signal) = match self.events(Instant::now() + next_wait, false) {
        Ok(events) => events,
        Err(error) => return Finish::Error(error),
      };
      if self.channel.is_none() {
        return Finish::OwnerLost;
      }
      if commands.stop {
        return Finish::Confirm(Reason::StopRequested);
      }
      if stop_signal {
        return Finish::Confirm(Reason::Signal);
      }
      match linux::reap(self.root.as_mut()) {
        Ok(_) if self.root.as_ref().is_some_and(Root::exited) => {
          return Finish::Confirm(Reason::RootExited);
        }
        Ok(Reap::Empty) => return Finish::Error(io::Error::other("root status was lost")),
        Ok(Reap::Batch) => next_wait = Duration::ZERO,
        Ok(Reap::Pending) => next_wait = RUN_INTERVAL,
        Err(error) => return Finish::Error(error),
      }
    }
  }

  fn clean(&mut self, finish: Finish) -> io::Result<()> {
    let start = Instant::now();
    let escalate = start + TERM_GRACE;
    let deadline = start + CLEANUP_TIMEOUT;
    let (reason, mut failure) = match finish {
      Finish::Confirm(reason) => (Some(reason), None),
      Finish::OwnerLost => (None, None),
      Finish::Error(error) => (None, Some(error)),
    };
    let mut send_term = true;
    while Instant::now() < deadline {
      // Always try to reap first. A procfs snapshot supplies candidates
      // only and can skip children during reparenting.
      let reap = match linux::reap(self.root.as_mut()) {
        Ok(Reap::Empty) => {
          if Instant::now() >= deadline {
            break;
          }
          if let Some(error) = failure {
            return Err(error);
          }
          return self.confirm(reason.ok_or_else(owner_lost)?, deadline);
        }
        Ok(reap) => reap,
        Err(error) => {
          failure.get_or_insert_with(|| io::Error::other(format!("waiting for children: {error}")));
          Reap::Pending
        }
      };
      let signal = if send_term {
        send_term = false;
        Some(libc::SIGTERM)
      } else if Instant::now() >= escalate {
        Some(libc::SIGKILL)
      } else {
        None
      };
      if let Some(signal) = signal {
        if let Err(error) = linux::signal_children(signal, deadline) {
          failure
            .get_or_insert_with(|| io::Error::other(format!("signaling direct children: {error}")));
        }
      }
      let delay = if reap == Reap::Batch {
        Duration::ZERO
      } else {
        CLEANUP_INTERVAL
      };
      let next = deadline.min(Instant::now() + delay);
      // After a protocol error, retain the outgoing half for the ERROR
      // diagnostic and stop reading from the peer.
      let result = if failure.is_some() {
        linux::poll(&mut [], next).map(|_| ())
      } else {
        self.events(next, false).map(|_| ())
      };
      if let Err(error) = result {
        failure.get_or_insert(error);
      }
    }
    Err(io::Error::new(
      io::ErrorKind::TimedOut,
      match failure {
        Some(error) => format!("cleanup not confirmed before deadline: {error}"),
        None => "cleanup not confirmed before deadline".to_owned(),
      },
    ))
  }

  fn confirm(&mut self, reason: Reason, deadline: Instant) -> io::Result<()> {
    let root_exit = self.root.as_mut().map(Root::outcome).transpose()?;
    let result = self.channel.as_ref().ok_or_else(owner_lost)?.send_before(
      Message::ExitConfirmed {
        reason: reason.wire(root_exit),
        root_exit,
        all_children_reaped: true,
      },
      deadline,
    );
    if result.is_err() {
      // A failed send may have left a partial frame. Close it before reporting another frame.
      self.channel.take();
    }
    result
  }

  fn events(&mut self, deadline: Instant, start_allowed: bool) -> io::Result<(Commands, bool)> {
    let channel = self.channel.as_mut();
    let socket = channel.as_ref().map_or(-1, |channel| channel.raw_fd());
    let deadline = channel
      .as_ref()
      .and_then(|channel| channel.deadline())
      .map_or(deadline, |frame_deadline| deadline.min(frame_deadline));
    let mut fds = [
      libc::pollfd {
        fd: socket,
        events: libc::POLLIN,
        revents: 0,
      },
      libc::pollfd {
        fd: self.signals.raw_fd(),
        events: libc::POLLIN,
        revents: 0,
      },
    ];
    linux::poll(&mut fds, deadline)?;
    let mut commands = Commands::default();
    if let Some(channel) = channel {
      if fds[0].revents & (libc::POLLERR | libc::POLLHUP | libc::POLLNVAL) != 0 {
        commands.closed = true;
      } else if fds[0].revents & libc::POLLIN != 0
        || channel
          .deadline()
          .is_some_and(|deadline| Instant::now() >= deadline)
      {
        commands = channel.receive(start_allowed)?;
      }
    }
    if commands.closed {
      self.channel.take();
    }
    Ok((commands, self.signals.stop_requested()?))
  }

  fn send(&self, message: Message<'_>) -> io::Result<()> {
    self.channel.as_ref().ok_or_else(owner_lost)?.send(message)
  }
}

fn owner_lost() -> io::Error {
  io::Error::new(io::ErrorKind::BrokenPipe, "control owner disconnected")
}
