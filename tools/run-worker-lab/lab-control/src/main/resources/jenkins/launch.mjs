import {createEmulator} from "./jenkins-emulator/emulator.mjs";

const emulator = createEmulator({
  host: "127.0.0.1",
  port: 0,
  emulatorMode: "polling",
  mode: "success",
  autoCompleteMs: 0,
  jobPath: "e2e/gate-job",
  publicUrl: "",
  username: "lab",
  token: process.env.LAB_JENKINS_SECRET,
  adminToken: process.env.LAB_JENKINS_ADMIN,
});
console.log(await emulator.start());
process.stdin.resume();
process.stdin.once("end", () => void emulator.stop());
