use serde::Deserialize;
use std::ffi::CString;
use std::io;
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd, RawFd};
use std::os::unix::ffi::OsStrExt;
use std::path::{Path, PathBuf};

#[derive(Deserialize)]
#[serde(tag = "mode", rename_all = "lowercase", deny_unknown_fields)]
pub enum Sandbox {
  Off {},
  Landlock {
    workspace: PathBuf,
    state: PathBuf,
    #[serde(rename = "readOnlyRoots")]
    roots: Vec<PathBuf>,
    agent: bool,
    cache: Option<PathBuf>,
  },
}

// Filesystem ABI 3 covers TRUNCATE (bit 14) and REFER (bit 13).
// Leave EXECUTE (bit 0) entirely outside the handled mask.
const WRITE: u64 = 1 << 1;
const READ: u64 = (1 << 2) | (1 << 3);
const FILE_CHANGE: u64 = WRITE | (1 << 14);
const ABI3: u64 = (1 << 15) - 2;
const IOCTL_DEV: u64 = 1 << 15;
const DEVICES: u64 = (1 << 6) | (1 << 11);

#[repr(C, packed)]
struct Beneath {
  allowed: u64,
  parent: i32,
}

fn checked(result: libc::c_long) -> io::Result<i32> {
  if result < 0 {
    Err(io::Error::last_os_error())
  } else {
    Ok(result as i32)
  }
}

fn open(root: RawFd, path: &Path) -> io::Result<OwnedFd> {
  let name = CString::new(
    path
      .strip_prefix("/")
      .map_err(|_| io::Error::other("relative sandbox path"))?
      .as_os_str()
      .as_bytes(),
  )?;
  let how = [libc::O_PATH as u64 | libc::O_CLOEXEC as u64, 0, 0x08 | 0x04]; // BENEATH | NO_SYMLINKS
                                                                            // SAFETY: name is NUL terminated and how contains the three u64 fields of open_how.
  let fd = checked(unsafe {
    libc::syscall(
      libc::SYS_openat2,
      root,
      name.as_ptr(),
      how.as_ptr(),
      std::mem::size_of_val(&how),
    )
  })?;
  // SAFETY: openat2 returned a new descriptor.
  Ok(unsafe { OwnedFd::from_raw_fd(fd) })
}

fn rule(set: &OwnedFd, path: OwnedFd, rights: u64, directory: bool) -> io::Result<()> {
  let mut stat = std::mem::MaybeUninit::uninit();
  // SAFETY: successful fstat fills stat and the descriptor is live.
  checked(unsafe { libc::fstat(path.as_raw_fd(), stat.as_mut_ptr()) } as _)?;
  let is_dir = unsafe { stat.assume_init() }.st_mode & libc::S_IFMT == libc::S_IFDIR;
  if directory && !is_dir {
    return Err(io::Error::other("expected sandbox directory"));
  }
  let attr = Beneath {
    allowed: if is_dir {
      rights
    } else {
      rights & (FILE_CHANGE | 4 | IOCTL_DEV)
    },
    parent: path.as_raw_fd(),
  };
  // SAFETY: packed attr matches landlock_path_beneath_attr, both descriptors are live.
  checked(unsafe {
    libc::syscall(
      libc::SYS_landlock_add_rule,
      set.as_raw_fd(),
      1u32,
      &attr,
      0u32,
    )
  })?;
  Ok(())
}

impl Sandbox {
  pub fn prepare(self, ssh_dir: Option<&Path>) -> io::Result<Option<OwnedFd>> {
    let Self::Landlock {
      workspace,
      state,
      roots,
      agent,
      cache,
    } = self
    else {
      return Ok(None);
    };
    let cwd = std::env::current_dir()?;
    if (agent && workspace != cwd)
      || !cwd.starts_with(&workspace)
      || !matches!(roots.len(), 0 | 2)
      || (!roots.is_empty() && (!agent || cache.is_some()))
      || cache
        .as_deref()
        .is_some_and(|p| p != Path::new("/var/cache/hgsdlc/dependencies"))
    {
      return Err(io::Error::other("invalid workspace policy"));
    }
    let mut paths = vec![workspace.as_path(), state.as_path()];
    paths.extend(roots.iter().map(PathBuf::as_path));
    paths.extend(cache.as_deref());
    // Landlock unions grants. Keep the SSH directory disjoint from all profile
    // paths, including both writable trees, even when it is their ancestor.
    for (i, p) in paths.iter().copied().chain(ssh_dir).enumerate() {
      let is_ssh_dir = i == paths.len();
      if !p.is_absolute()
        || ["/tmp/workspace", "/home/app", "/tmp/runs", "/tmp/assistant"]
          .iter()
          .any(|base| p == Path::new(base))
        || [
          "/proc", "/sys", "/usr", "/etc", "/dev", "/opt", "/app", "/var/run", "/run", "/bin",
          "/sbin", "/lib", "/lib64", "/boot",
        ]
        .iter()
        .any(|base| p.starts_with(base))
        || (!is_ssh_dir && p.starts_with("/home/app"))
        || (is_ssh_dir && p.parent() == Some(Path::new("/home")))
        || p
          .components()
          .any(|c| matches!(c, std::path::Component::ParentDir))
        || p
          .as_os_str()
          .as_bytes()
          .split(|b| *b == b'/')
          .any(|c| c == b".")
        || p.parent() == Some(Path::new("/"))
        || p.parent().is_none()
        || paths[..i]
          .iter()
          .any(|q| p.starts_with(q) || q.starts_with(p))
      {
        return Err(io::Error::other("broad or overlapping sandbox path"));
      }
    }
    // SAFETY: ABI query takes no user pointer.
    let abi = checked(unsafe {
      libc::syscall(
        libc::SYS_landlock_create_ruleset,
        std::ptr::null::<u8>(),
        0usize,
        1u32,
      )
    })?;
    if abi < 3 {
      return Err(io::Error::other("Landlock ABI 3 required"));
    }
    let ioctl = if abi >= 5 { IOCTL_DEV } else { 0 };
    let handled = ABI3 | ioctl;
    // SAFETY: the first field of landlock_ruleset_attr is a u64.
    let fd =
      checked(unsafe { libc::syscall(libc::SYS_landlock_create_ruleset, &handled, 8usize, 0u32) })?;
    // SAFETY: create_ruleset returned a new descriptor.
    let set = unsafe { OwnedFd::from_raw_fd(fd) };
    let root = std::fs::File::open("/")?;
    let pin = |p: &Path| open(root.as_raw_fd(), p);
    let work = pin(&workspace)?;
    let relative = cwd.strip_prefix(&workspace).unwrap();
    let sub = if relative.as_os_str().is_empty() {
      work.try_clone()?
    } else {
      open(work.as_raw_fd(), &Path::new("/").join(relative))?
    };
    use std::os::unix::fs::MetadataExt;
    let actual = std::fs::metadata(".")?;
    let expected = std::fs::File::from(sub).metadata()?;
    if (actual.dev(), actual.ino()) != (expected.dev(), expected.ino()) {
      return Err(io::Error::other("cwd changed"));
    }
    rule(&set, work, ABI3 & !DEVICES, true)?;
    rule(&set, pin(&state)?, ABI3 & !DEVICES, true)?;
    for path in roots.iter().chain(cache.iter()) {
      rule(&set, pin(path)?, READ, true)?;
    }
    if let Some(path) = ssh_dir {
      rule(&set, pin(path)?, READ, true)?;
    }
    for path in [
      "/usr/bin",
      "/usr/lib",
      "/usr/local/bin",
      "/usr/local/lib",
      "/usr/share",
      "/usr/libexec",
      "/usr/sbin",
      "/usr/include",
      "/usr/local/include",
      "/usr/local/share",
      "/opt/java",
      "/opt/gradle",
      "/usr/share/maven",
      "/etc/ld.so.cache",
      "/etc/hosts",
      "/etc/resolv.conf",
      "/etc/nsswitch.conf",
      "/etc/host.conf",
      "/etc/gai.conf",
      "/etc/services",
      "/etc/ssl/certs",
      "/etc/ssl/openssl.cnf",
      "/etc/ca-certificates",
      "/etc/profile",
      "/etc/profile.d",
      "/etc/bash.bashrc",
      "/etc/localtime",
      "/etc/passwd",
      "/etc/group",
      "/etc/os-release",
      "/etc/alternatives",
      "/etc/java-21-openjdk",
      "/etc/gitconfig",
      "/etc/terminfo",
      "/proc/cpuinfo",
      "/proc/meminfo",
      "/proc/stat",
      "/proc/loadavg",
      "/proc/sys/kernel",
      "/sys/devices/system/cpu",
      "/sys/devices/system/node",
      "/sys/fs/cgroup",
      "/dev/urandom",
      "/dev/random",
      "/dev/zero",
    ] {
      match std::fs::canonicalize(path) {
        Ok(real) => rule(&set, pin(&real)?, READ, false)?,
        Err(e) if e.kind() == io::ErrorKind::NotFound => (),
        Err(e) => return Err(e),
      }
    }
    rule(
      &set,
      pin(Path::new("/dev/null"))?,
      READ | WRITE | ioctl,
      false,
    )?;
    Ok(Some(set))
  }
}

/// SAFETY: called only by the post-fork child with a live ruleset descriptor.
pub unsafe fn restrict_child(fd: RawFd) -> Result<(), [i32; 2]> {
  if libc::prctl(libc::PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0 {
    return Err([1, *libc::__errno_location()]);
  }
  if libc::syscall(libc::SYS_landlock_restrict_self, fd, 0u32) != 0 {
    return Err([2, *libc::__errno_location()]);
  }
  libc::close(fd);
  Ok(())
}
