// Copyright (c) 2026 The Open Engine Company. See LICENSE-zeroshot.
#![cfg(target_os = "linux")]

mod support;

use serde_json::json;
use std::fs;
use std::path::Path;
use std::thread;
use std::time::{Duration, Instant};
use support::{assert_reaped, Launch};

const TREE: &str = include_str!("fixtures/detached-tree.sh");

#[test]
fn stop_reaps_only_its_tree_and_owner_loss_reaps_the_neighbor() {
  let mut stopped = Launch::spawn(&["/bin/sh", "-c", TREE]);
  let mut neighbor = Launch::spawn(&["/bin/sh", "-c", TREE]);
  stopped.ready();
  neighbor.ready();
  stopped.start();
  neighbor.start();
  let (stopped_root, stopped_writer) = (stopped.pid_from("root"), stopped.pid_from("writer"));
  let (neighbor_root, neighbor_writer) = (neighbor.pid_from("root"), neighbor.pid_from("writer"));

  let cleanup_started = Instant::now();
  stopped.write(&[support::request("STOP"), support::request("STOP")].concat());
  assert_eq!(
    stopped.confirmed("STOP_REQUESTED"),
    json!({"kind": "signal", "value": libc::SIGKILL})
  );
  assert!(cleanup_started.elapsed() < Duration::from_secs(6));
  assert_reaped(stopped_root);
  assert_reaped(stopped_writer);
  assert!(Path::new(&format!("/proc/{neighbor_root}")).exists());
  assert!(Path::new(&format!("/proc/{neighbor_writer}")).exists());
  assert!(neighbor.helper.try_wait().unwrap().is_none());
  let heartbeat = neighbor.directory.join("heartbeat");
  let previous_length = fs::metadata(&heartbeat).unwrap().len();
  let deadline = Instant::now() + Duration::from_secs(2);
  while fs::metadata(&heartbeat).unwrap().len() == previous_length {
    assert!(Instant::now() < deadline, "neighbor stopped writing");
    thread::sleep(Duration::from_millis(5));
  }

  neighbor.owner.take();
  assert!(!neighbor.wait().success());
  assert_reaped(neighbor_root);
  assert_reaped(neighbor_writer);
}

#[test]
fn nested_subreaper_and_its_detached_children_are_all_reaped() {
  const NESTED: &str = "HGSDLC_NATIVE_TEST_NESTED_SUBREAPER";
  if std::env::var_os(NESTED).is_some() {
    // This is the isolated payload copy of this test, so its children adopt
    // into an intermediate subreaper before the real helper has to take over.
    unsafe {
      assert_eq!(libc::prctl(libc::PR_SET_CHILD_SUBREAPER, 1, 0, 0, 0), 0);
      libc::signal(libc::SIGTERM, libc::SIG_IGN);
    }
    fs::write("nested", format!("{}\n", std::process::id())).unwrap();
    std::process::Command::new("/bin/sh")
      .args(["-c", TREE])
      .status()
      .unwrap();
    return;
  }

  let fixture = std::env::current_exe().unwrap();
  let mut launch = Launch::spawn_with(
    &[
      fixture.to_str().unwrap(),
      "--exact",
      "nested_subreaper_and_its_detached_children_are_all_reaped",
    ],
    |command| {
      command.env(NESTED, "1");
    },
  );
  launch.ready();
  launch.start();
  let nested = launch.pid_from("nested");
  let shell = launch.pid_from("root");
  let writer = launch.pid_from("writer");
  let status_path = format!("/proc/{writer}/status");
  let expected_parent = format!("PPid:\t{nested}");
  let deadline = Instant::now() + Duration::from_secs(2);
  while !fs::read_to_string(&status_path)
    .unwrap()
    .lines()
    .any(|line| line == expected_parent)
  {
    assert!(
      Instant::now() < deadline,
      "writer never adopted by the nested subreaper"
    );
    thread::sleep(Duration::from_millis(5));
  }

  launch.send("STOP");
  assert_eq!(
    launch.confirmed("STOP_REQUESTED"),
    json!({"kind": "signal", "value": libc::SIGKILL})
  );
  for pid in [nested, shell, writer] {
    assert_reaped(pid);
  }
}

#[test]
fn cleanup_reaps_the_tree_while_descendants_fork_and_exit() {
  let mut launch = Launch::spawn(&[
    "/bin/sh",
    "-c",
    "trap '' TERM
     /bin/sh -c 'while :; do /bin/true & echo $! >> forks; wait \"$!\"; sleep .02; done' &
     echo $! > churn
     echo $$ > root
     exec sleep 60",
  ]);
  launch.ready();
  launch.start();
  let root = launch.pid_from("root");
  let churn = launch.pid_from("churn");
  support::wait_for(&launch.directory.join("forks"));
  launch.send("STOP");
  assert_eq!(
    launch.confirmed("STOP_REQUESTED"),
    json!({"kind": "signal", "value": libc::SIGKILL})
  );
  assert_reaped(root);
  assert_reaped(churn);
}
