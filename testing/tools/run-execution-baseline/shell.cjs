'use strict';
const fs=require('node:fs');
const path=require('node:path');
const {spawn,execFileSync}=require('node:child_process');
const mode=process.argv[2];
const uuid=/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i;
const id=process.cwd().split(path.sep).find(part=>uuid.test(part));
if(!id)throw new Error('Cannot locate Run ID in command workspace '+process.cwd());
const pod=process.env.POD_NAME||process.env.HOSTNAME||'host';
const dir=path.join(process.env.TICK_FIXTURE_ROOT||'/tmp/workspace/.tick-acceptance',id);
fs.mkdirSync(dir,{recursive:true});
const events=path.join(dir,'events.jsonl');
function emit(event,extra={}){fs.appendFileSync(events,JSON.stringify({at:new Date().toISOString(),event,id,pod,pid:process.pid,mode,...extra})+'\n');}
function alive(pid){try{process.kill(pid,0);return true;}catch(err){return err.code!=='ESRCH';}}
function repo(){return execFileSync('git',['rev-parse','--show-toplevel'],{encoding:'utf8'}).trim();}
function summary(){console.log('STEP_SUMMARY:\n```json\n'+JSON.stringify({step_id:mode,attempt:1,status:'done',route:'on_success',exit_code:0,actions:['fixture completed '+mode]})+'\n```');}
function readRows(){return fs.readFileSync(events,'utf8').trim().split('\n').filter(Boolean).map(s=>JSON.parse(s));}
const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
async function main(){
 if(mode==='fixture-shell-writer'){
  const interval=setInterval(()=>fs.appendFileSync(path.join(dir,'shell-heartbeat'),'x'),30);
  process.on('SIGTERM',()=>{emit('shell-writer-sigterm');setTimeout(()=>{clearInterval(interval);emit('shell-writer-exit');process.exit(0);},200);});
  emit('shell-writer-start');return;
 }
 emit('shell-start');
 if(mode==='mixed-shell'){
  const rows=readRows();
  const first=rows.find(x=>x.event==='prompt-start'&&x.node==='ai-1');
  const writer=rows.find(x=>x.event==='child-start'&&x.node==='ai-1');
  if(!first||!writer)throw new Error('AI fixture evidence missing');
  const heartbeat=path.join(dir,'writer-heartbeat');
  const size=fs.statSync(heartbeat).size;
  await sleep(180);
  if(fs.statSync(heartbeat).size!==size||alive(first.pid)||alive(writer.childPid))throw new Error('AI writer survives at shell entry');
  const head=execFileSync('git',['rev-parse','HEAD'],{encoding:'utf8'}).trim();
  // Hidden pre-attempt commit is verified against the persisted DB checkpoint_ref by the harness.
  const cwd=repo();
  if(fs.readFileSync(path.join(cwd,'tick-detached-writer.txt'),'utf8').trim()!=='live fixture writer')throw new Error('Final writer file missing');
  emit('checkpoint',{head,cwd,writerPid:writer.childPid,agentPid:first.pid,heartbeatSize:size});
 }
 if(['mixed-shell','shell-to-ai'].includes(mode)){
  const child=spawn('node',[__filename,'fixture-shell-writer'],{detached:true,stdio:'ignore'});child.unref();
  emit('shell-child-start',{childPid:child.pid});
  await sleep(120);
 }
 if(['shell-hold','shell-to-ai'].includes(mode)){
  emit('shell-held');
  const deadline=Date.now()+180000;
  while(!fs.existsSync(path.join(dir,'release-shell'))){if(Date.now()>deadline)throw new Error('shell hold timed out');await sleep(50);}
 }
 if(mode==='shell-independent'){
  // Used for concurrent Stop evidence; holds until released by operator.
  while(!fs.existsSync(path.join(dir,'release-shell'))){fs.appendFileSync(path.join(dir,'independent-heartbeat'),'x');await sleep(50);}
 }
 summary();emit('shell-complete');
}
main().catch(e=>{emit('shell-error',{message:e.message});console.error(e.message);process.exitCode=1;});
