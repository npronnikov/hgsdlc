import {spawn, execFileSync} from 'node:child_process'
import {createServer} from 'node:http'
import {createServer as createTlsServer} from 'node:https'
import {appendFileSync, mkdtempSync, writeFileSync, mkdirSync, rmSync, readdirSync, readFileSync} from 'node:fs'
import {join} from 'node:path'
import {tmpdir} from 'node:os'
import {once} from 'node:events'
import {createInterface} from 'node:readline'
import {randomUUID} from 'node:crypto'
import assert from 'node:assert/strict'

const cli = process.env.QWEN_TEST_CLI || 'qwen'
const fixture = process.argv[2] === '--serve'
const tls = process.argv[3] === '--tls'
if (!fixture) assert.equal(execFileSync(cli,['--version'],{encoding:'utf8'}).trim(),process.env.QWEN_TEST_VERSION || readFileSync(new URL('../../deploy/backend.Dockerfile',import.meta.url),'utf8')
  .match(/^ARG QWEN_CLI_VERSION=(.+)$/m)[1])
const key = randomUUID()
if (fixture) writeFileSync('key',key,{mode:0o600})
const calls = []
const server = tls
  ? createTlsServer({key:readFileSync('test.key'), cert:readFileSync('test.crt')})
  : createServer()
server.on('request', async (req, res) => {
  let body = ''
  for await (const chunk of req) body += chunk
  if (req.url === '/v1/models' && req.headers.authorization === 'Bearer '+key) {
    const ids = ['claude-test-a','claude-test-b',...Array.from({length:11}, (_,i)=>'test-'+i)]
    res.writeHead(200, {'content-type':'application/json'}).end(JSON.stringify({data:ids.map(id=>({id}))}))
    return
  }
  if (req.url !== '/v1/messages' || req.headers.authorization !== 'Bearer '+key && req.headers['x-api-key'] !== key) {
    res.writeHead(403).end()
    return
  }
  const {model, messages, tools = []} = JSON.parse(body)
  if (!['claude-test-a','claude-test-b'].includes(model)) {
    res.writeHead(400).end()
    return
  }
  calls.push(model)
  if (fixture) {
    appendFileSync('observed',model+'\n')
    const content = messages.at(-1)?.content
    // Ignore title and suggestion requests. On resume Qwen can refresh the
    // deferred tool names in a system reminder earlier in the conversation.
    if (Array.isArray(content) && content.some(part => part.text === 'MCP startup probe')) {
      const names = JSON.stringify([tools, messages]).match(/slow_[a-z]+/g) ?? []
      appendFileSync('tools.jsonl',JSON.stringify([...new Set(names)])+'\n')
    }
  }
  res.writeHead(200, {'content-type':'text/event-stream'})
  const usage = {input_tokens:10, output_tokens:1}
  function event(type, fields = {}) {
    res.write('event: '+type+'\ndata: '+JSON.stringify({type,...fields})+'\n\n')
  }
  event('message_start',{message:{id:'msg_test',type:'message',role:'assistant',content:[],model,usage}})
  event('content_block_start',{index:0,content_block:{type:'text',text:''}})
  event('content_block_delta',{index:0,delta:{type:'text_delta',text:'OK'}})
  event('content_block_stop',{index:0})
  event('message_delta',{delta:{stop_reason:'end_turn',stop_sequence:null},usage})
  event('message_stop')
  res.end()
})
if (tls) server.on('tlsClientError', () => writeFileSync('tls-failed','yes'))
server.listen(0,'127.0.0.1')
await once(server,'listening')
const baseUrl = (tls ? 'https' : 'http')+'://127.0.0.1:'+server.address().port
if (fixture) {
  console.log(baseUrl)
  process.stdin.resume()
  process.stdin.on('end',()=>server.close())
  await once(server,'close')
  process.exit(0)
}
const id = 'claude-test-a'
const provider = {id, name:'Example', baseUrl, envKey:'OPENAI_API_KEY'}
const settings = {security:{auth:{selectedType:'anthropic',baseUrl}},model:{name:id,baseUrl},
  modelProviders:{anthropic:[provider]}}

function scan(dir) {
  for (const entry of readdirSync(dir,{withFileTypes:true})) {
    const path = join(dir,entry.name)
    if (entry.isDirectory()) scan(path)
    if (entry.isFile() && readFileSync(path).includes(key)) throw Error('Credential persisted')
  }
}

async function probe(label, config, withKey, success) {
  const root = mkdtempSync(join(tmpdir(),'qwen-test-'))
  const env = {PATH:process.env.PATH,HOME:join(root,'home'),QWEN_HOME:join(root,'config'),
    QWEN_RUNTIME_DIR:join(root,'runtime'),TMPDIR:join(root,'tmp')}
  const cwd = join(root,'work')
  for (const path of [cwd,env.HOME,env.QWEN_HOME,env.QWEN_RUNTIME_DIR,env.TMPDIR]) mkdirSync(path)
  if (config) writeFileSync(join(env.QWEN_HOME,'settings.json'),JSON.stringify(config))
  // Block external TCP even if the CLI falls back to a built-in endpoint.
  const guard = join(root,'local.cjs')
  writeFileSync(guard,`
    const socket = require('node:net').Socket.prototype
    const connect = socket.connect
    socket.connect = function(...args) {
      const options = Array.isArray(args[0]) ? args[0][0] : args[0]
      if (options.host !== '127.0.0.1') throw Error('offline')
      return connect.apply(this,args)
    }`)
  env.NODE_OPTIONS = '--require='+guard
  if (withKey) env.OPENAI_API_KEY = key
  const child = spawn(cli,['--acp'],{cwd,env})
  const closed = once(child,'close')
  const lines = createInterface({input:child.stdout})[Symbol.asyncIterator]()
  let leaked = false
  let output = ''
  child.stdin.on('error',()=>{})
  child.stderr.on('data',data => {output += data})
  const timeout = setTimeout(()=>child.kill('SIGKILL'),30000)
  const before = calls.length
  async function rpc(method,params,id) {
    child.stdin.write(JSON.stringify({jsonrpc:'2.0',method,params,id})+'\n')
    for (;;) {
      const {value,done} = await lines.next()
      if (done) throw Error('ACP closed')
      leaked ||= value.includes(key)
      const msg = JSON.parse(value)
      if (msg.id === id && !msg.method) return msg
      if (msg.params?.update?.content?.text === 'OK') reply = true
    }
  }
  let reply = false
  try {
    assert.ok((await rpc('initialize',{protocolVersion:1,clientCapabilities:{}},1)).result)
    const session = await rpc('session/new',{cwd,mcpServers:[]},2)
    console.log(label,'session',!!session.result)
    if (session.result) {
      const response = await rpc('session/prompt',{sessionId:session.result.sessionId,prompt:[{type:'text',text:'OK'}]},3)
      console.log('prompt',!!response.result, 'accepted',calls.length-before)
      assert.equal(!!response.result && reply,success)
    } else assert.ok(!success && session.error)
    assert.equal(calls.length > before, success)
    assert.ok(calls.slice(before).every(model => model === id))
    assert.ok(!readFileSync(guard).includes(key))
    assert.ok(child.exitCode === null)
    scan(root)
  } finally {
    child.kill()
    await closed
    clearTimeout(timeout)
    scan(root)
    rmSync(root,{recursive:true})
    assert.ok(!leaked && !output.includes(key))
  }
}

try {
  await probe('key only',null,true,false)
  await probe('Anthropic',settings,true,true)
  delete settings.security.auth.baseUrl
  delete settings.model.baseUrl
  delete provider.name
  await probe('provider URL only',settings,true,true)
  const {security,model,modelProviders} = settings
  await probe('no protocol',{model,modelProviders},true,false)
  await probe('implicit model',{security,modelProviders},true,true)
  delete provider.baseUrl
  await probe('missing URL',settings,true,false)
  provider.baseUrl = baseUrl
  await probe('no key',settings,false,false)
  provider.envKey = 'ANTHROPIC_API_KEY'
  await probe('wrong envKey',settings,true,false)
  console.log('8 passed')
} finally {
  server.close()
}
