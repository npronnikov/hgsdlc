#[cfg(target_os = "linux")]
mod fd;
#[cfg(target_os = "linux")]
mod landlock;
#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
mod protocol;
#[cfg(target_os = "linux")]
mod self_check;
#[cfg(target_os = "linux")]
mod supervisor;

use std::process::ExitCode;

fn main() -> ExitCode {
  let args: Vec<_> = std::env::args_os().skip(1).collect();
  if args.len() == 1 && args[0] == "--version" {
    println!("hgsdlc-process-supervisor {}", env!("CARGO_PKG_VERSION"));
    return ExitCode::SUCCESS;
  }
  #[cfg(target_os = "linux")]
  {
    if (args.len() == 1 || args.len() == 2 && (args[1] == "off" || args[1] == "landlock"))
      && args[0] == "self-check"
    {
      return match self_check::run(args.len() == 2 && args[1] == "landlock") {
        Ok(()) => ExitCode::SUCCESS,
        Err(error) => {
          eprintln!("process supervisor self-check failed: {error}");
          ExitCode::FAILURE
        }
      };
    }
    if let [run, ticket_option, ticket, control_option, socket, separator, argv @ ..] =
      args.as_slice()
    {
      if run == "run"
        && ticket_option == "--ticket"
        && control_option == "--control"
        && separator == "--"
        && !argv.is_empty()
      {
        return supervisor::run(ticket, socket, argv);
      }
    }
    eprintln!(
            "Usage: hgsdlc-process-supervisor --version | self-check [off|landlock] | run --ticket <uuid> --control <unix-socket-path> -- <program> [args...]"
        );
  }
  #[cfg(not(target_os = "linux"))]
  eprintln!("Process supervision requires Linux");
  ExitCode::from(2)
}
