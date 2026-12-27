#![cfg(target_os = "linux")]

mod support;

use serde_json::{json, Value};
use std::fs;
use std::io::{Read, Write};
use std::os::unix::fs::{symlink, DirBuilderExt, PermissionsExt};
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicUsize, Ordering};
use support::{request, Launch};

struct Pair(PathBuf);

impl Pair {
  fn create() -> Self {
    static NEXT: AtomicUsize = AtomicUsize::new(0);
    let base = std::env::temp_dir().join(format!(
      "ll-check-{}-{}",
      std::process::id(),
      NEXT.fetch_add(1, Ordering::Relaxed)
    ));
    fs::DirBuilder::new().mode(0o700).create(&base).unwrap();
    for dir in ["one", "two", "state", "judge"] {
      let path = base.join(dir);
      fs::DirBuilder::new().mode(0o700).create(&path).unwrap();
      fs::write(path.join("probe"), dir).unwrap();
    }
    Self(base)
  }

  fn launch(&self, argv: &[&str], cwd: &str, policy: Value) {
    let mut launch = Launch::spawn_with(argv, |cmd| {
      cmd
        .current_dir(self.0.join(cwd))
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    });
    launch.ready();
    let mut frame: Value = serde_json::from_slice(&request("START")).unwrap();
    frame["sandbox"] = policy;
    launch
      .helper
      .stdin
      .take()
      .unwrap()
      .write_all(b"hello\n")
      .unwrap();
    launch.write(format!("{frame}\n").as_bytes());
    launch.receive("STARTED");
    let result = launch.confirmed("ROOT_EXITED");
    let mut diagnostics = String::new();
    launch
      .helper
      .stderr
      .take()
      .unwrap()
      .read_to_string(&mut diagnostics)
      .unwrap();
    assert_eq!(
      result,
      json!({"kind":"exitCode","value":0}),
      "{diagnostics}"
    );
    let mut response = String::new();
    launch
      .helper
      .stdout
      .take()
      .unwrap()
      .read_to_string(&mut response)
      .unwrap();
    assert_eq!(response, "hello");
  }

  fn profile(&self, agent: bool) -> Value {
    json!({"mode":"landlock","agent":agent,"workspace":self.0.join("one"),"state":self.0.join("state"),"readOnlyRoots":[]})
  }
}

impl Drop for Pair {
  fn drop(&mut self) {
    let _ = fs::remove_dir_all(&self.0);
  }
}

#[test]
fn same_uid_shell_and_detached_build_keep_only_their_tree() {
  let pair = Pair::create();
  let workspace = pair.0.join("one");
  fs::create_dir(workspace.join("repo")).unwrap();
  symlink("../two/probe", workspace.join("escape")).unwrap();
  fs::copy("/bin/sh", workspace.join("unlisted-tool")).unwrap();
  fs::set_permissions(
    workspace.join("unlisted-tool"),
    fs::Permissions::from_mode(0o700),
  )
  .unwrap();
  let environment = format!("/proc/{}/environ", std::process::id());
  // Only test the ability to open the file. Never read or log environment data.
  let baseline = fs::File::open(&environment).is_ok();
  eprintln!("procfs denied before Landlock: {}", !baseline);
  pair.launch(
    &[
      "/bin/sh",
      "-ec",
      r#"
    test "$(cat ../two/probe)" = two
    test "$(cat probe)" = one
    read -r msg; printf %s "$msg"
  "#,
    ],
    "one",
    json!({"mode":"off"}),
  );
  let script = r#"
    read -r msg; printf %s "$msg"
    test -z "${HGSDLC_SUPERVISOR_NONCE+x}"
    for fd in /proc/self/fd/{3..32}; do
      test ! -S "$fd" || exit 32
    done
    if ( : < "$1" ) 2>/dev/null; then exit 33; fi
    cd "$2"
    test "$(cat probe)" = one
    echo test > .auth
    test "$(cat .auth)" = test
    echo private > ../state/file
    if cat escape >/dev/null 2>&1; then exit 34; fi
    if (echo changed > ../two/probe) 2>/dev/null; then exit 35; fi
    if (touch ../outside) 2>/dev/null; then exit 36; fi
    if truncate -s0 ../two/probe 2>/dev/null; then exit 37; fi
    if mv .auth ../two/stolen 2>/dev/null; then exit 38; fi
    ./unlisted-tool -ec 'if cat ../two/probe >/dev/null 2>&1; then exit 39; fi; echo built > build'
    setsid -w /bin/sh -ec 'if cat ../two/probe >/dev/null 2>&1; then exit 40; fi; echo tested > tests'
  "#;
  for (agent, cwd) in [(true, "one"), (false, "one/repo")] {
    pair.launch(
      &[
        "/bin/bash",
        "--noprofile",
        "--norc",
        "-ec",
        script,
        "probe",
        &environment,
        workspace.to_str().unwrap(),
      ],
      cwd,
      pair.profile(agent),
    );
    for name in ["tests", "build"] {
      fs::remove_file(workspace.join(name)).unwrap();
    }
    assert!(!pair.0.join("outside").exists());
    assert_eq!(fs::read(pair.0.join("two/probe")).unwrap(), b"two");
  }
}

#[test]
fn judge_consumes_links_or_absolute_inputs_and_cannot_change_either() {
  let pair = Pair::create();
  let left = pair.0.join("one");
  let right = pair.0.join("two");
  let judge = pair.0.join("judge");
  let policy = json!({"mode":"landlock","workspace":judge,"agent":true,"state":pair.0.join("state"),"readOnlyRoots":[left,right]});
  let script = r#"
    set -eu
    test "$#" -eq 2 || exit 50
    for input in "$@"; do
      test -r "$input/probe" || exit 51
      if (printf changed > "$input/probe") 2>/dev/null; then exit 52; fi
    done
    printf '{}\n' > sandbox-probe.json
    read -r msg; printf %s "$msg"
  "#;
  for links in [true, false] {
    let input = |name: &str, target: &Path| {
      if links {
        let link = judge.join(name);
        symlink(target, &link).unwrap();
        link
      } else {
        target.to_owned()
      }
    };
    let a = input("base", &left);
    let b = input("candidate", &right);
    pair.launch(
      &[
        "/bin/bash",
        "-c",
        script,
        "judge",
        a.to_str().unwrap(),
        b.to_str().unwrap(),
      ],
      "judge",
      policy.clone(),
    );
    if links {
      fs::remove_file(a).unwrap();
      fs::remove_file(b).unwrap();
    }
    assert_eq!(fs::read(left.join("probe")).unwrap(), b"one");
    assert_eq!(fs::read(right.join("probe")).unwrap(), b"two");
    let result = judge.join("sandbox-probe.json");
    assert_eq!(fs::read(&result).unwrap(), b"{}\n");
    fs::remove_file(result).unwrap();
  }
}

#[test]
fn shared_dependency_is_read_only() {
  let cache = Path::new("/var/cache/hgsdlc/dependencies");
  if !cache.is_dir() {
    eprintln!("Shared cache mount absent, set it up for the image acceptance suite");
    return;
  }
  let pair = Pair::create();
  // An image can provide this synthetic artifact on an immutable mount.
  let mut marker = cache.join("landlock-probe");
  let temporary = !marker.exists();
  if temporary {
    marker = cache.join(format!("test-dependency-{}", std::process::id()));
    let mut file = fs::File::create_new(&marker).unwrap();
    file.write_all(b"cached").unwrap();
  }
  for agent in [true, false] {
    let mut policy = pair.profile(agent);
    policy["cache"] = json!(cache);
    pair.launch(
      &[
        "/bin/sh",
        "-ec",
        r#"
      test "$(cat "$1")" = cached
      if (echo changed > "$1") 2>/dev/null; then exit 60; fi
      read -r msg; printf %s "$msg"
    "#,
        "probe",
        marker.to_str().unwrap(),
      ],
      "one",
      policy,
    );
  }
  assert_eq!(fs::read(&marker).unwrap(), b"cached");
  if temporary {
    fs::remove_file(marker).unwrap();
  }
}
