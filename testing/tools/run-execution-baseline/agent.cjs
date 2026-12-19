/* Deterministic, network-free ACP peer for isolated tick acceptance. */
'use strict';
const fs = require('node:fs');
const path = require('node:path');
const readline = require('node:readline');
const {spawn} = require('node:child_process');
const {randomUUID} = require('node:crypto');
const id = process.env.HGSDLC_ACP_RUN_ID;
const root = process.env.HGSDLC_ACP_WORKSPACE_ROOT;
const pod = process.env.POD_NAME || process.env.HOSTNAME || 'host';
const launch = randomUUID();
const base = process.env.TICK_FIXTURE_ROOT || '/tmp/workspace/.tick-acceptance';
const events = path.join(base, id || 'unknown');
fs.mkdirSync(events, {recursive: true});
function emit(event, details={}) {
  const row = {at: new Date().toISOString(), event, id, pod, launch, pid: process.pid, ...details};
  fs.appendFileSync(path.join(events, 'events.jsonl'), JSON.stringify(row) + '\n');
}
function reply(r, result) {
  if (r.id !== undefined) process.stdout.write(JSON.stringify({jsonrpc:'2.0', id:r.id, result}) + '\n');
}
function error(r, message) {
  if (r.id !== undefined) process.stdout.write(JSON.stringify({jsonrpc:'2.0',id:r.id,error:{code:-32603,message}}) + '\n');
}
function chunk(sessionId, text) {
  process.stdout.write(JSON.stringify({jsonrpc:'2.0',method:'session/update',params:{
    sessionId,update:{sessionUpdate:'agent_message_chunk',content:{type:'text',text}}
  }}) + '\n');
}
const models = {availableModels:[{modelId:'fixture-model',name:'Tick fixture model',description:'deterministic ACP'}],currentModelId:'fixture-model'};
const timers = new Map();
const activeChildren = new Set();
const seenPrompts = new Map();
function released(name) {
  return fs.existsSync(path.join(events, name));
}
function writeFinalOutput(r, sessionId, node, visit) {
  if (node) {
    const summary = {step_id:node,attempt:1,status:'success',actions:['fixture completed '+node]};
    chunk(sessionId, 'STEP_SUMMARY:\n```json\n'+JSON.stringify(summary)+'\n```\n');
  } else {
    chunk(sessionId, 'fixture assistant reply '+visit+'\n');
  }
  emit('prompt-complete', {node,sessionId,visit});
  reply(r, {stopReason:'end_turn'});
}
function holdPrompt(r, sessionId, node, visit, barrier) {
  // Emit a partial chunk so disconnect tests observe stream output before releasing the prompt.
  if (!node) chunk(sessionId, 'fixture partial output '+('deterministic streaming fixture text '.repeat(8))+'\n');
  emit('prompt-held',{node,visit,barrier,sessionId});
  const start = Date.now();
  const timer = setInterval(() => {
    if (!released(barrier) && Date.now()-start < 90000) return;
    clearInterval(timer); timers.delete(r.id);
    if (released(barrier)) writeFinalOutput(r,sessionId,node,visit);
    else error(r,'fixture hold timeout');
  }, 50);
  timers.set(r.id,{timer,sessionId,request:r});
}
function processPrompt(r) {
  const p = r.params || {};
  const sessionId = p.sessionId;
  const text = (p.prompt || []).map(x => x.text || '').join('\n');
  const marker = [...text.matchAll(/TICK_FIXTURE_NODE=([a-z0-9-]+);/g)].at(-1);
  const node = marker?.[1] || null;
  const visit = (seenPrompts.get(node) || 0) + 1;
  seenPrompts.set(node, visit);
  emit('prompt-start',{node,sessionId,visit,historyFirst:text.includes('fixture-history-first'),historySecond:text.includes('fixture-history-second'),hold:text.includes('TICK_FIXTURE_ASSISTANT_HOLD')});
  if (node === 'ai-1') {
    // Native supervisor must terminate this detached writer before the shell attempt/checkpoint.
    const repoRoot = fs.existsSync(path.join(root,'main','.git')) ? path.join(root,'main') : root;
    const child = spawn('node',[__filename,'writer', events, repoRoot, launch],{detached:true,stdio:'ignore'});
    activeChildren.add(child.pid); child.unref();
    emit('child-start',{node,childPid:child.pid});
    return setTimeout(() => writeFinalOutput(r,sessionId,node,visit), 180);
  }
  if (node === 'ai-3' || node === 'ai-after-shell') {
    const rows = fs.readFileSync(path.join(events,'events.jsonl'),'utf8').trim().split('\n').map(s=>JSON.parse(s));
    const child = rows.find(x=>x.event==='shell-child-start');
    if (!child) return error(r,'shell child evidence missing');
    try { process.kill(child.childPid,0); return error(r,'shell child still alive at AI entry'); } catch (e) { if(e.code !== 'ESRCH') return error(r,'shell exit could not be verified'); }
    emit('shell-exit-verified',{node,childPid:child.childPid});
  }
  if (node === 'ai-hold') return holdPrompt(r,sessionId,node,visit,'release-ai');
  if (!node && text.includes('TICK_FIXTURE_ASSISTANT_HOLD') && !released('assistant-hold-used')) {
    fs.writeFileSync(path.join(events,'assistant-hold-used'),'used');
    return holdPrompt(r,sessionId,node,visit,'release-assistant');
  }
  writeFinalOutput(r,sessionId,node,visit);
}
if (process.argv[2] === 'writer') {
  const [, , , fixtureDir, repoRoot, parentLaunch] = process.argv;
  const heartbeat = path.join(fixtureDir, 'writer-heartbeat');
  const repoFile = path.join(repoRoot, 'tick-detached-writer.txt');
  function writerEvent(event) {
    fs.appendFileSync(path.join(fixtureDir,'events.jsonl'),JSON.stringify({at:new Date().toISOString(),event,id,pod,pid:process.pid,parentLaunch})+'\n');
  }
  writerEvent('writer-start');
  // Deliberately keep writing until actual process exit. The output itself is deterministic fixture data.
  const interval = setInterval(() => {fs.appendFileSync(heartbeat,'x');fs.writeFileSync(repoFile,'live fixture writer\n');}, 30);
  process.on('SIGTERM', () => {
    writerEvent('writer-sigterm');
    // A small bounded pause exposes the Stop/cleanup overlap without exceeding supervisor timeout.
    setTimeout(() => {clearInterval(interval);writerEvent('writer-exit');process.exit(0);},1250);
  });
} else {
  emit('launch');
  let signalRecorded=false;
  process.on('SIGTERM',() => {if (!signalRecorded) {signalRecorded=true;emit('agent-sigterm');} process.exit(0);});
  process.on('exit',()=>emit('agent-exit'));
  const rl = readline.createInterface({input:process.stdin,crlfDelay:Infinity});
  rl.on('line',line => {
    let r;
    try { r=JSON.parse(line); } catch { return; }
    const p = r.params || {};
    emit('request',{method:r.method,sessionId:p.sessionId}); // no prompt/credentials in evidence
    switch(r.method) {
      case 'initialize': return reply(r,{protocolVersion:1,agentCapabilities:{loadSession:true,promptCapabilities:{embeddedContext:true}},agentInfo:{name:'tick-fixture',version:'1.0'}});
      case 'session/new': return reply(r,{sessionId:randomUUID(),models});
      case 'session/load': return reply(r,{sessionId:p.sessionId,models});
      case 'session/set_model': case 'session/set_config_option': return reply(r,{});
      case 'qwen/status/session/tasks': return reply(r,{v:1,sessionId:p.sessionId,tasks:[]});
      case 'session/prompt': return processPrompt(r);
      case 'session/cancel':
        for (const [requestId, held] of timers) if (held.sessionId===p.sessionId) {
          clearInterval(held.timer); timers.delete(requestId); reply(held.request,{stopReason:'cancelled'});
        }
        emit('cancel',{sessionId:p.sessionId}); return reply(r,{});
      default: return reply(r,{});
    }
  });
  rl.on('close',()=>{emit('eof'); process.exit(0);});
}
