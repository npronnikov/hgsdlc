/* Git smart-HTTP fixture; no remote network or credentials. */
'use strict';
const fs=require('node:fs');
const http=require('node:http');
const {execFileSync,spawn}=require('node:child_process');
const root=process.env.TICK_GIT_ROOT||'/data/git';
fs.mkdirSync(root,{recursive:true});
function git(args, cwd=root){return execFileSync('git',args,{cwd,stdio:['ignore','pipe','pipe']});}
const repo=root+'/tick.git';
if(!fs.existsSync(repo+'/HEAD')){
  const source=root+'/source';
  fs.mkdirSync(source,{recursive:true});
  git(['init','-b','main'],source);
  fs.writeFileSync(source+'/README.md','# Tick acceptance fixture\n');
  git(['add','.'],source);
  git(['-c','user.name=Tick Fixture','-c','user.email=tick-fixture@example.test','commit','-m','Initial'],source);
  git(['clone','--bare',source,repo]);
  git(['--git-dir',repo,'config','http.receivepack','true']);
}
http.createServer((req,res)=>{
  const url=new URL(req.url,'http://fixture');
  if(url.pathname==='/health'){res.end('healthy');return;}
  if(!url.pathname.startsWith('/tick.git/')){res.writeHead(404);res.end('not found');return;}
  const child=spawn('git',['http-backend'],{env:{...process.env,GIT_PROJECT_ROOT:root,GIT_HTTP_EXPORT_ALL:'1',PATH_INFO:url.pathname,QUERY_STRING:url.search.slice(1),REQUEST_METHOD:req.method,CONTENT_TYPE:req.headers['content-type']||'',CONTENT_LENGTH:req.headers['content-length']||'',HTTP_GIT_PROTOCOL:req.headers['git-protocol']||'',REMOTE_USER:'fixture'},stdio:['pipe','pipe','pipe']});
  req.pipe(child.stdin); let buffered=Buffer.alloc(0),parsed=false;
  child.stdout.on('data',data=>{
    if(parsed){res.write(data);return;}
    buffered=Buffer.concat([buffered,data]); const split=buffered.indexOf('\r\n\r\n');
    if(split<0)return;
    let status=200,headers={};
    for(const header of buffered.subarray(0,split).toString().split('\r\n')){
      const colon=header.indexOf(':');if(colon<0)continue;const key=header.slice(0,colon).trim(),value=header.slice(colon+1).trim();
      if(key.toLowerCase()==='status')status=Number.parseInt(value,10);else headers[key]=value;
    }
    res.writeHead(status,headers);res.write(buffered.subarray(split+4));parsed=true;buffered=Buffer.alloc(0);
  });
  child.stderr.on('data',()=>{});
  child.on('error',()=>{if(!res.headersSent)res.writeHead(503);res.end();});
  child.on('close',code=>{if(!parsed&&!res.headersSent)res.writeHead(code===0?200:502);res.end();});
}).listen(Number(process.env.PORT||8088),'0.0.0.0');
