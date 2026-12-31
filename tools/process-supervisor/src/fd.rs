// Copyright (c) 2026 The Open Engine Company. See LICENSE-zeroshot.

use std::fs;
use std::io;
use std::os::fd::{FromRawFd, OwnedFd, RawFd};

pub fn close_inherited() -> io::Result<()> {
  // SAFETY: this standalone single-threaded helper owns all inherited descriptors.
  // Called before opening any supervisor descriptors. Payload stdio is preserved.
  if unsafe { libc::syscall(libc::SYS_close_range, 3_u32, u32::MAX, 0_u32) } == 0 {
    return Ok(());
  }

  // Old kernels or seccomp may block close_range. An rlimit-based fallback
  // could miss inherited descriptors already open above a lowered limit.
  let mut descriptors = Vec::new();
  for entry in fs::read_dir("/proc/thread-self/fd")? {
    let name = entry?.file_name();
    let fd: RawFd = name
      .to_str()
      .and_then(|name| name.parse().ok())
      .ok_or_else(|| io::Error::other("invalid procfs descriptor entry"))?;
    if fd >= 3 {
      descriptors.push(fd);
    }
  }
  // read_dir is closed before the first close. Its own former descriptor may
  // appear in the list and is now unused.
  for fd in descriptors {
    close(fd);
  }
  Ok(())
}

pub fn close_stdio() {
  for fd in 0..=2 {
    close(fd);
  }
}

fn close(fd: RawFd) {
  // SAFETY: callers own these descriptor numbers. Linux closes them even on EINTR.
  unsafe { libc::close(fd) };
}

pub fn above_stdio(fd: OwnedFd) -> io::Result<OwnedFd> {
  use std::os::fd::AsRawFd;

  if fd.as_raw_fd() > 2 {
    return Ok(fd);
  }
  // SAFETY: fcntl duplicates a valid owned descriptor. The original drops on return.
  let duplicated = unsafe { libc::fcntl(fd.as_raw_fd(), libc::F_DUPFD_CLOEXEC, 3) };
  // SAFETY: successful fcntl returned a newly owned descriptor.
  unsafe { owned(duplicated) }
}

// SAFETY: a nonnegative argument must be a live descriptor owned by the caller.
pub unsafe fn owned(fd: RawFd) -> io::Result<OwnedFd> {
  if fd < 0 {
    return Err(io::Error::last_os_error());
  }
  // SAFETY: caller passes a newly acquired, exclusively owned descriptor.
  Ok(unsafe { OwnedFd::from_raw_fd(fd) })
}
