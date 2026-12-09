#!/usr/bin/env node
// Standalone cross-repository integration check. It uses the configured upstream
// DSH PR2 plugin, synthetic host events, and the packaged assistant source stage.
// Required environment: PADNOTE_DSH_PLUGIN, PADNOTE_ASSISTANT_STAGE,
// PADNOTE_ASSISTANT_PYTHON. No npm packages or real DSH credentials are used.
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises'
import { spawn, spawnSync } from 'node:child_process'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import http from 'node:http'
import https from 'node:https'

const pluginRoot = process.env.PADNOTE_DSH_PLUGIN
const stageRoot = process.env.PADNOTE_ASSISTANT_STAGE
const python = process.env.PADNOTE_ASSISTANT_PYTHON
if (!pluginRoot || !stageRoot || !python) {
  console.error('Set PADNOTE_DSH_PLUGIN, PADNOTE_ASSISTANT_STAGE, and PADNOTE_ASSISTANT_PYTHON.')
  process.exit(2)
}

const resolvedPlugin = resolve(pluginRoot)
const stage = resolve(stageRoot)
const { createPadNoteProvider } = await import(pathToFileURL(join(resolvedPlugin, 'lib/padnote-provider.js')))
const root = await mkdtemp(join(tmpdir(), 'padnote-dsh-e2e-'))
const workspace = join(root, 'workspace')
const dshHome = join(root, 'dsh-home')
const dshData = join(dshHome, 'storages', 'dsh-note-to-learn')
const state = join(root, 'assistant-state')
const session = { id: 'session-e2e', header: { cwd: workspace } }
const owner = 'padnote-e2e-window'
let receiveEvent
let service
let provider
let pinAgent

function failSafe(condition, message) {
  assert.ok(condition, message)
}

async function freePort() {
  const server = createServer()
  await new Promise((resolvePromise, reject) => {
    server.once('error', reject)
    server.listen(0, '127.0.0.1', resolvePromise)
  })
  const port = server.address().port
  await new Promise(resolvePromise => server.close(resolvePromise))
  return port
}

function request(urlValue, { method = 'GET', headers = {}, body, agent } = {}) {
  const url = new URL(urlValue)
  const transport = url.protocol === 'https:' ? https : http
  const data = body === undefined ? undefined : Buffer.from(typeof body === 'string' ? body : JSON.stringify(body))
  const requestHeaders = { ...headers }
  if (data && !requestHeaders['content-type']) requestHeaders['content-type'] = 'application/json'
  if (data) requestHeaders['content-length'] = String(data.length)
  return new Promise((resolvePromise, reject) => {
    const req = transport.request(url, { method, headers: requestHeaders, agent }, response => {
      const chunks = []
      response.on('data', chunk => chunks.push(chunk))
      response.on('end', () => resolvePromise({
        status: response.statusCode,
        headers: response.headers,
        bytes: Buffer.concat(chunks),
      }))
    })
    req.setTimeout(12000, () => req.destroy(new Error('E2E request timed out')))
    req.once('error', reject)
    req.end(data)
  })
}

function jsonResult(response, status, label) {
  failSafe(response.status === status, `${label} returned HTTP ${response.status}`)
  try { return JSON.parse(response.bytes.toString('utf8')) }
  catch { throw new Error(`${label} did not return JSON`) }
}

function decodeHtml(value) {
  return value.replace(/&quot;/g, '"').replace(/&#x27;/g, "'")
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&')
}

function formBody(fields) {
  return new URLSearchParams(fields).toString()
}

async function adminPage(url) {
  const response = await request(url)
  failSafe(response.status === 200, 'Assistant management page is unavailable')
  return response.bytes.toString('utf8')
}

async function waitForAdmin(url, child) {
  const deadline = Date.now() + 20000
  while (Date.now() < deadline) {
    if (child.exitCode !== null) throw new Error('Staged assistant exited before becoming ready')
    try {
      const html = await adminPage(url)
      if (html.includes('pair-instance')) return html
    } catch { /* Wait for the local service to finish starting. */ }
    await new Promise(resolvePromise => setTimeout(resolvePromise, 200))
  }
  throw new Error('Staged assistant did not become ready')
}

function makeBundle(pngPath, noteId, revision, title, instruction) {
  const helper = join(import.meta.dirname, 'build_dsh_selection_bundle.py')
  const result = spawnSync(python, [helper, '--png', pngPath, '--note-id', noteId,
    '--revision', String(revision), '--title', title, '--instruction', instruction],
  { encoding: 'utf8', maxBuffer: 2 * 1024 * 1024 })
  failSafe(result.status === 0, 'Selection bundle fixture could not be prepared')
  return JSON.parse(result.stdout)
}

function emit(type, data) {
  if (typeof receiveEvent !== 'function') throw new Error('Synthetic DSH session was unexpectedly detached')
  receiveEvent(session, { type, data })
}

async function completeDshTurn(taskId, turn, answerText, pngBytes) {
  const draft = await provider.control(workspace, { session: session.id, owner, action: 'draft', id: taskId })
  failSafe(draft.text.includes(taskId), 'DSH draft lost its task identity')
  const output = join(workspace, '.padnote-tasks', taskId, 'result.png')
  await writeFile(output, pngBytes)
  emit('turn/start', { turn })
  emit('user/message', { source: { kind: 'user' }, content: [{ type: 'text', text: draft.text }] })
  emit('assistant/message', {
    turn,
    message: { content: [{ type: 'text', text: `${answerText}\n![plot](.padnote-tasks/${taskId}/result.png)` }] },
  })
  emit('turn/end', { turn, reason: { kind: 'completed' } })
}

async function main() {
  await mkdir(workspace)
  await mkdir(dshHome)
  const fixtureRoot = join(resolvedPlugin, 'test', 'fixtures', 'padnote')
  const minPngPath = join(fixtureRoot, 'minimum.png')
  const maxPngPath = join(fixtureRoot, 'maximum.png')
  const [minPng, maxPng] = await Promise.all([readFile(minPngPath), readFile(maxPngPath)])
  failSafe(!minPng.equals(maxPng), 'DSH PNG fixtures must be distinct')

  provider = createPadNoteProvider(dshData, {
    sessionFor: id => id === session.id ? session : null,
    onEvent: callback => {
      receiveEvent = callback
      return () => { if (receiveEvent === callback) receiveEvent = undefined }
    },
    onDispose: () => () => {},
  })
  const enabled = await provider.control(workspace, { session: session.id, owner, action: 'enable' })
  failSafe(typeof enabled.instance_id === 'string', 'Upstream DSH plugin did not enable a provider')

  const adminPort = await freePort()
  let apiPort = await freePort()
  while (apiPort === adminPort) apiPort = await freePort()
  let lanPort = await freePort()
  while (lanPort === adminPort || lanPort === apiPort) lanPort = await freePort()
  const env = {
    ...process.env,
    DSH_HOME: dshHome,
    PADNOTE_CONNECTION_STATE_DIR: state,
    PYTHONDONTWRITEBYTECODE: '1',
  }
  service = spawn(python, [join(stage, 'start.py'), '--state-dir', state,
    '--admin-port', String(adminPort), '--api-port', String(apiPort), '--lan',
    '--lan-port', String(lanPort), '--no-browser'],
  { env, stdio: ['ignore', 'pipe', 'pipe'] })
  let assistantOutput = ''
  service.stdout.on('data', chunk => { assistantOutput = (assistantOutput + chunk).slice(-8192) })
  service.stderr.on('data', chunk => { assistantOutput = (assistantOutput + chunk).slice(-8192) })
  const adminUrl = `http://127.0.0.1:${adminPort}/`
  let html = await waitForAdmin(adminUrl, service)

  const csrf = html.match(/name="csrf" value="([^"]+)"/)?.[1]
  const instanceSelect = html.match(/<select id="pair-instance"[^>]*>([\s\S]*?)<\/select>/)?.[1]
  const instanceId = instanceSelect?.match(/<option value="([^"]+)"/)?.[1]
  const addressSelect = html.match(/<select name="address" required>([\s\S]*?)<\/select>/)?.[1]
  const address = addressSelect?.match(/<option value="([^\"]+)"/)?.[1]
  failSafe(Boolean(csrf && instanceId && address), 'DSH provider is not available in the staged assistant')

  await request(`${adminUrl}admin/lan-pair-codes`, {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: formBody({ csrf, instance_id: instanceId, address }),
  })
  html = await adminPage(adminUrl)
  const payloadText = html.match(/<textarea id="pair-payload"[^>]*>([\s\S]*?)<\/textarea>/)?.[1]
  failSafe(Boolean(payloadText), 'Assistant did not produce a pairing payload')
  const pair = JSON.parse(decodeHtml(payloadText))
  const certPath = join(state, 'lan-cert.pem')
  const certificate = await readFile(certPath)
  const expectedPin = String(pair.cert_sha256).toLowerCase()
  pinAgent = new https.Agent({
    keepAlive: false,
    ca: certificate,
    checkServerIdentity(_hostname, peer) {
      const actual = createHash('sha256').update(peer.raw).digest('hex')
      return actual === expectedPin ? undefined : new Error('Certificate pin mismatch')
    },
  })
  const apiUrl = `${pair.url}/padnote/v1`
  const pairRequest = jsonResult(await request(`${apiUrl}/pair/request`, {
    method: 'POST', agent: pinAgent,
    body: { code: pair.code, device_id: 'tablet-dsh-e2e', device_name: 'DSH E2E tablet' },
  }), 202, 'Pair request')
  await request(`${adminUrl}admin/pair-requests/${pairRequest.request_id}/approve`, {
    method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: formBody({ csrf }),
  })
  const claimed = jsonResult(await request(`${apiUrl}/pair/claim`, {
    method: 'POST', agent: pinAgent,
    body: { request_id: pairRequest.request_id, poll_token: pairRequest.poll_token },
  }), 200, 'Pair claim')
  const connection = claimed.connections.find(item => item.instance_id === instanceId)
  failSafe(Boolean(connection?.token), 'Pair claim did not return the DSH connection token')

  const authHeaders = { authorization: `Bearer ${connection.token}` }
  const capabilities = jsonResult(await request(`${apiUrl}/agents/${instanceId}/capabilities`, {
    headers: authHeaders, agent: pinAgent,
  }), 200, 'DSH capabilities')
  failSafe(capabilities.kind === 'dsh' && capabilities.features.selection_image_bundle === true,
    'Paired DSH capabilities do not advertise selection images')
  const runsUrl = `${apiUrl}/agents/${instanceId}/runs`

  const tasks = [
    { id: 'padnote-dsh-e2e-minimum', noteId: 'selection-minimum', revision: 4,
      title: 'Minimum point', input: 'Identify the minimum point shown in the selected graph.',
      conclusion: 'Minimum: (2, -1)', png: minPng, pngPath: minPngPath },
    { id: 'padnote-dsh-e2e-maximum', noteId: 'selection-maximum', revision: 11,
      title: 'Maximum point', input: 'Identify the maximum point shown in the selected graph.',
      conclusion: 'Maximum: (-1, 4)', png: maxPng, pngPath: maxPngPath },
  ]
  for (const task of tasks) {
    task.bundle = makeBundle(task.pngPath, task.noteId, task.revision, task.title, task.input)
    task.body = {
      client_task_id: task.id,
      title: task.title,
      input: task.input,
      source: { note_id: task.noteId, note_revision: task.revision },
      required_capability: 'selection_image_bundle',
      expected_outputs: ['image'],
      bundle_base64: task.bundle.bundle_base64,
      bundle_sha256: task.bundle.bundle_sha256,
    }
  }
  const submitted = []
  for (const task of tasks) {
    const result = jsonResult(await request(runsUrl, {
      method: 'POST', agent: pinAgent,
      headers: { ...authHeaders, 'idempotency-key': task.id },
      body: task.body,
    }), 202, `Submit ${task.title}`)
    task.remoteTaskId = result.task_id
    submitted.push(result)
  }
  failSafe(submitted[0].task_id !== submitted[1].task_id, 'Distinct selection tasks collided')
  for (const task of tasks) {
    const stagedSelection = await readFile(join(workspace, '.padnote-tasks', task.id, 'selection.png'))
    failSafe(stagedSelection.equals(task.png), `${task.title} selection bytes changed before DSH delivery`)
  }

  // Complete in reverse order to catch any accidental "latest task" association.
  await completeDshTurn(tasks[1].remoteTaskId, 1, tasks[1].conclusion, tasks[1].png)
  await completeDshTurn(tasks[0].remoteTaskId, 2, tasks[0].conclusion, tasks[0].png)
  for (const task of tasks) {
    const result = jsonResult(await request(`${runsUrl}/${task.remoteTaskId}`, {
      headers: authHeaders, agent: pinAgent,
    }), 200, `Read ${task.title}`)
    failSafe(result.status === 'completed' && result.source.note_id === task.noteId &&
      result.source.note_revision === task.revision, `${task.title} result lost its source identity`)
    failSafe(result.output.includes(task.conclusion) && result.artifacts.length === 1,
      `${task.title} result is incomplete`)
    const image = await request(`${runsUrl}/${task.remoteTaskId}/artifacts/image`, {
      headers: authHeaders, agent: pinAgent,
    })
    failSafe(image.status === 200 && image.bytes.equals(task.png), `${task.title} PNG bytes do not match`)
    failSafe(createHash('sha256').update(image.bytes).digest('hex') === task.bundle.selection_sha256,
      `${task.title} PNG SHA-256 does not match its selected image`)
    failSafe(result.artifacts[0].sha256 === createHash('sha256').update(task.png).digest('hex'),
      `${task.title} artifact digest does not match its bytes`)
  }

  const retry = jsonResult(await request(runsUrl, {
    method: 'POST', agent: pinAgent,
    headers: { ...authHeaders, 'idempotency-key': tasks[0].id },
    body: tasks[0].body,
  }), 202, 'Same-ID retry')
  failSafe(retry.task_id === tasks[0].remoteTaskId && retry.status === 'completed',
    'Same-ID retry did not return the original completed DSH task')
  const hostState = await provider.control(workspace, { session: session.id, owner, action: 'status' })
  failSafe(hostState.tasks.length === 2, 'Same-ID retry created another DSH task')

  const live = await request(`${adminUrl}admin/live`, { headers: { 'x-padnote-csrf': csrf } })
  failSafe(live.status === 200, 'Assistant live state could not be read for revocation')
  const connectionsHtml = JSON.parse(live.bytes.toString('utf8')).connections_html
  const connectionId = connectionsHtml.match(/action="\/admin\/connections\/([A-Za-z0-9_.:-]+)\/revoke"/)?.[1]
  failSafe(Boolean(connectionId), 'Paired connection is missing from the assistant state')
  await request(`${adminUrl}admin/connections/${connectionId}/revoke`, {
    method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: formBody({ csrf }),
  })
  const revokedRead = await request(`${runsUrl}/${tasks[0].remoteTaskId}/artifacts/image`, {
    headers: authHeaders, agent: pinAgent,
  })
  failSafe(revokedRead.status === 401, 'Bridge token still worked after revocation')
  const afterRevoke = await provider.control(workspace, { session: session.id, owner, action: 'status' })
  failSafe(afterRevoke.devices.length === 0, 'DSH provider did not receive connection revocation')

  console.log(JSON.stringify({
    result: 'pass',
    assistant_source: stage,
    dsh_plugin: resolvedPlugin,
    paired_selection_tasks: tasks.length,
    same_id_retry: 'reused completed task',
    output_pngs: tasks.length,
    revoked: true,
  }))
}

try {
  await main()
} catch (error) {
  console.error(`DSH E2E failed: ${error?.message || 'unknown error'}`)
  process.exitCode = 1
} finally {
  pinAgent?.destroy()
  provider?.dispose()
  if (service && service.exitCode === null) {
    service.kill('SIGTERM')
    await Promise.race([
      new Promise(resolvePromise => service.once('close', resolvePromise)),
      new Promise(resolvePromise => setTimeout(resolvePromise, 3000)),
    ])
    if (service.exitCode === null) service.kill('SIGKILL')
  }
  await rm(root, { recursive: true, force: true })
}
