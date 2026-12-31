use crate::{fd, linux};
use serde::{Deserialize, Serialize};
use std::fs;
use std::io::{self, Read};
use std::os::fd::{AsRawFd, RawFd};
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::MetadataExt;
use std::os::unix::net::UnixStream;
use std::path::Path;
use std::time::{Duration, Instant};

pub(crate) const VERSION: u8 = 2;
pub(crate) const MAX_FRAME: usize = 4096;
const MAX_READS: usize = 4;
const IO_TIMEOUT: Duration = Duration::from_secs(2);

pub struct Identity {
  pub ticket: String,
  pub nonce: String,
}

#[derive(Serialize)]
struct Frame<'a> {
  v: u8,
  ticket: &'a str,
  nonce: &'a str,
  #[serde(flatten)]
  message: Message<'a>,
}

#[derive(Serialize)]
#[serde(tag = "type", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Message<'a> {
  Hello {
    pid: u32,
  },
  Ready,
  Started {
    #[serde(rename = "rootPid")]
    root_pid: libc::pid_t,
  },
  ExitConfirmed {
    reason: &'a str,
    #[serde(rename = "rootExit")]
    root_exit: Option<linux::RootExit>,
    #[serde(rename = "allChildrenReaped")]
    all_children_reaped: bool,
  },
  Error {
    message: &'a str,
  },
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Request {
  v: u8,
  ticket: String,
  nonce: String,
  #[serde(rename = "type")]
  command: Command,
  #[serde(default, deserialize_with = "present")]
  sandbox: Option<crate::landlock::Sandbox>,
}

#[derive(Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
enum Command {
  Start,
  Stop,
}

fn present<'de, D: serde::Deserializer<'de>>(
  d: D,
) -> Result<Option<crate::landlock::Sandbox>, D::Error> {
  Deserialize::deserialize(d).map(Some)
}

#[derive(Default)]
pub struct Commands {
  pub start: Option<crate::landlock::Sandbox>,
  pub stop: bool,
  pub closed: bool,
}

pub struct Channel {
  socket: UnixStream,
  identity: Identity,
  partial: Vec<u8>,
  deadline: Option<Instant>,
}

impl Channel {
  pub fn connect(path: &Path, identity: Identity) -> io::Result<Self> {
    if !path.is_absolute() {
      return Err(invalid("control socket path must be absolute"));
    }

    // SAFETY: gets the effective UID of this process.
    let uid = unsafe { libc::geteuid() };
    let parent = fs::metadata(
      path
        .parent()
        .ok_or_else(|| invalid("missing socket directory"))?,
    )?;
    if !parent.is_dir() || parent.uid() != uid || parent.mode() & 0o777 != 0o700 {
      return Err(invalid(
        "control socket directory must be owned by this UID with mode 0700",
      ));
    }

    // SAFETY: a zero-filled sockaddr_un is a valid starting value.
    let mut address: libc::sockaddr_un = unsafe { std::mem::zeroed() };
    let bytes = path.as_os_str().as_bytes();
    if bytes.len() >= address.sun_path.len() || bytes.contains(&0) {
      return Err(invalid("control socket path does not fit in sockaddr_un"));
    }
    address.sun_family = libc::AF_UNIX as libc::sa_family_t;
    for (destination, source) in address.sun_path.iter_mut().zip(bytes) {
      *destination = *source as libc::c_char;
    }
    let length =
      (std::mem::offset_of!(libc::sockaddr_un, sun_path) + bytes.len() + 1) as libc::socklen_t;

    // SAFETY: socket creates the control descriptor. The subsequent connect
    // uses the initialized sockaddr_un and its exact path length.
    let socket = fd::above_stdio(unsafe {
      fd::owned(libc::socket(
        libc::AF_UNIX,
        libc::SOCK_STREAM | libc::SOCK_CLOEXEC | libc::SOCK_NONBLOCK,
        0,
      ))
    }?)?;
    let raw = socket.as_raw_fd();
    if unsafe { libc::connect(raw, (&address as *const libc::sockaddr_un).cast(), length) } < 0 {
      let error = io::Error::last_os_error();
      // A Linux AF_UNIX EAGAIN means the peer backlog is full. No connect
      // is pending in that case, so reject this launch.
      if error.raw_os_error() != Some(libc::EINPROGRESS) {
        return Err(error);
      }
      wait_writable(raw, Instant::now() + IO_TIMEOUT)?;
      let socket_error: libc::c_int = socket_option(raw, libc::SO_ERROR)?;
      if socket_error != 0 {
        return Err(io::Error::from_raw_os_error(socket_error));
      }
    }

    let credentials = peer_credentials(raw)?;
    if credentials.uid != uid {
      return Err(invalid("control peer UID does not match"));
    }
    Ok(Self {
      socket: UnixStream::from(socket),
      identity,
      partial: Vec::with_capacity(MAX_FRAME),
      deadline: None,
    })
  }

  pub fn raw_fd(&self) -> RawFd {
    self.socket.as_raw_fd()
  }

  pub fn deadline(&self) -> Option<Instant> {
    self.deadline
  }

  pub fn receive(&mut self, start_allowed: bool) -> io::Result<Commands> {
    let mut commands = Commands::default();
    let mut bytes = [0; MAX_FRAME];
    for _ in 0..MAX_READS {
      if self
        .deadline
        .is_some_and(|deadline| Instant::now() >= deadline)
      {
        return Err(io::Error::new(
          io::ErrorKind::TimedOut,
          "incomplete control frame",
        ));
      }
      match self.socket.read(&mut bytes) {
        Ok(0) => {
          commands.closed = true;
          return Ok(commands);
        }
        Ok(count) => {
          for &byte in &bytes[..count] {
            self.consume(byte, start_allowed, &mut commands)?;
          }
        }
        Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
        Err(error) if error.kind() == io::ErrorKind::WouldBlock => return Ok(commands),
        Err(error) => return Err(error),
      }
    }
    Err(invalid("control burst exceeds the v2 limit"))
  }

  fn consume(&mut self, byte: u8, start_allowed: bool, commands: &mut Commands) -> io::Result<()> {
    if byte == b'\n' {
      let request: Request = serde_json::from_slice(&self.partial)
        .map_err(|error| invalid(format!("malformed control frame: {error}")))?;
      if request.v != VERSION
        || request.ticket != self.identity.ticket
        || request.nonce != self.identity.nonce
      {
        return Err(invalid("control frame version, ticket or nonce mismatch"));
      }
      if matches!(request.command, Command::Start) != request.sandbox.is_some() {
        return Err(invalid("invalid sandbox field"));
      }
      match request.command {
        Command::Start if commands.stop => {}
        Command::Start if start_allowed && commands.start.is_none() => {
          commands.start = request.sandbox
        }
        Command::Start => return Err(invalid("START has already been consumed")),
        Command::Stop => commands.stop = true,
      }
      self.partial.clear();
      self.deadline = None;
    } else {
      if self.partial.len() == MAX_FRAME - 1 {
        return Err(invalid("control frame exceeds 4096 bytes"));
      }
      if self.partial.is_empty() {
        self.deadline = Some(Instant::now() + IO_TIMEOUT);
      }
      self.partial.push(byte);
    }
    Ok(())
  }

  pub fn send(&self, message: Message<'_>) -> io::Result<()> {
    self.send_before(message, Instant::now() + IO_TIMEOUT)
  }

  pub fn send_before(&self, message: Message<'_>, absolute_deadline: Instant) -> io::Result<()> {
    let frame = Frame {
      v: VERSION,
      ticket: &self.identity.ticket,
      nonce: &self.identity.nonce,
      message,
    };
    let mut bytes = serde_json::to_vec(&frame)?;
    bytes.push(b'\n');
    if bytes.len() > MAX_FRAME {
      return Err(invalid("outgoing control frame exceeds 4096 bytes"));
    }
    let deadline = (Instant::now() + IO_TIMEOUT).min(absolute_deadline);
    let mut remaining = bytes.as_slice();
    while !remaining.is_empty() {
      if Instant::now() >= deadline {
        return Err(io::Error::new(
          io::ErrorKind::TimedOut,
          "control write timed out",
        ));
      }
      // SAFETY: the owned socket is live and remaining points to bytes still to send.
      let written = unsafe {
        libc::send(
          self.raw_fd(),
          remaining.as_ptr().cast(),
          remaining.len(),
          libc::MSG_NOSIGNAL,
        )
      };
      match written {
        1.. => remaining = &remaining[written as usize..],
        0 => return Err(io::ErrorKind::WriteZero.into()),
        _ => {
          let error = io::Error::last_os_error();
          match error.kind() {
            io::ErrorKind::Interrupted => {}
            io::ErrorKind::WouldBlock => wait_writable(self.raw_fd(), deadline)?,
            _ => return Err(error),
          }
        }
      }
    }
    Ok(())
  }
}

pub(crate) fn peer_credentials(fd: RawFd) -> io::Result<libc::ucred> {
  socket_option(fd, libc::SO_PEERCRED)
}

fn socket_option<T: Copy>(fd: RawFd, name: libc::c_int) -> io::Result<T> {
  let mut result = std::mem::MaybeUninit::<T>::uninit();
  let mut length = std::mem::size_of::<T>() as libc::socklen_t;
  // SAFETY: private callers pair the option with its exact Linux ABI type.
  if unsafe {
    libc::getsockopt(
      fd,
      libc::SOL_SOCKET,
      name,
      result.as_mut_ptr().cast(),
      &mut length,
    )
  } != 0
  {
    return Err(io::Error::last_os_error());
  }
  if length as usize != std::mem::size_of::<T>() {
    return Err(invalid("unexpected socket option size"));
  }
  Ok(unsafe { result.assume_init() })
}

fn wait_writable(fd: RawFd, deadline: Instant) -> io::Result<()> {
  let mut fds = [libc::pollfd {
    fd,
    events: libc::POLLOUT,
    revents: 0,
  }];
  if !linux::poll(&mut fds, deadline)? {
    return Err(io::Error::new(
      io::ErrorKind::TimedOut,
      "control socket timed out",
    ));
  }
  Ok(())
}

fn invalid(message: impl Into<Box<dyn std::error::Error + Send + Sync>>) -> io::Error {
  io::Error::new(io::ErrorKind::InvalidData, message)
}

#[cfg(test)]
mod tests {
  use super::*;

  #[test]
  fn confirmation_after_cleanup_deadline_cannot_reach_the_owner() {
    let (socket, mut peer) = UnixStream::pair().unwrap();
    socket.set_nonblocking(true).unwrap();
    peer.set_nonblocking(true).unwrap();
    let channel = Channel {
      socket,
      identity: Identity {
        ticket: "ddefa062-f9d2-48d0-b375-6df5816f2c7a".to_owned(),
        nonce: "bdcc9096d8fa8aac37427ed558d1bd02".to_owned(),
      },
      partial: Vec::new(),
      deadline: None,
    };
    let confirmation = Message::ExitConfirmed {
      reason: "NEVER_STARTED",
      root_exit: None,
      all_children_reaped: true,
    };
    let expired = Instant::now() - Duration::from_secs(1);
    let send = channel.send_before(confirmation, expired);
    let read = peer.read(&mut [0; 1]);
    assert_eq!(send.unwrap_err().kind(), io::ErrorKind::TimedOut);
    assert_eq!(read.unwrap_err().kind(), io::ErrorKind::WouldBlock);
  }
}
