// Copyright (c) 2026 The Open Engine Company. See LICENSE-zeroshot.
#![cfg(target_os = "linux")]

mod support;

use serde_json::json;
use std::path::Path;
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

  stopped.write(&[support::request("STOP"), support::request("STOP")].concat());
  assert_eq!(
    stopped.confirmed("STOP_REQUESTED"),
    json!({"kind": "signal", "value": libc::SIGKILL})
  );
  assert_reaped(stopped_root);
  assert_reaped(stopped_writer);
  assert!(Path::new(&format!("/proc/{neighbor_root}")).exists());
  assert!(Path::new(&format!("/proc/{neighbor_writer}")).exists());
  assert!(neighbor.helper.try_wait().unwrap().is_none());

  neighbor.owner.take();
  assert!(!neighbor.wait().success());
  assert_reaped(neighbor_root);
  assert_reaped(neighbor_writer);
}
