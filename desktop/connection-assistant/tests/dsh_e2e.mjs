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
import { join, relative, resolve, sep } from 'node:path'
import { pathToFileURL } from 'node:url'
import http from 'node:http'
import https from 'node:https'
import { deflateSync } from 'node:zlib'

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
const automatic = process.argv.includes('--automatic')
const standalone = process.argv.includes('--plugin-only')
const nativeInbox = []
let notifyIdle
const activeAgent = {
  id: session.id, session, status: 'idle', inbox: { nextTurn: [], nextStep: [] },
  followup(message) { nativeInbox.push(message) },
}
let receiveEvent
let service
let provider
let pinAgent
let phase = 'initialization'
let serviceStderr = ''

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

const glyphs = {
  '0': ['01110','10001','10011','10101','11001','10001','01110'],
  '1': ['00100','01100','00100','00100','00100','00100','01110'],
  '2': ['01110','10001','00001','00010','00100','01000','11111'],
  '4': ['00010','00110','01010','10010','11111','00010','00010'],
  '(': ['00010','00100','01000','01000','01000','00100','00010'],
  ')': ['01000','00100','00010','00010','00010','00100','01000'],
  '+': ['00000','00100','00100','11111','00100','00100','00000'],
  '-': ['00000','00000','00000','11111','00000','00000','00000'],
  '=': ['00000','11111','00000','11111','00000','00000','00000'],
  '^': ['00100','01010','10001','00000','00000','00000','00000'],
  'x': ['00000','10001','01010','00100','01010','10001','00000'],
  'y': ['00000','10001','01010','00100','00100','00100','00100'],
}

function pngCrc(bytes) {
  let crc = 0xffffffff
  for (const byte of bytes) {
    crc ^= byte
    for (let bit = 0; bit < 8; bit++) crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0)
  }
  return (crc ^ 0xffffffff) >>> 0
}

function pngChunk(type, data) {
  const name = Buffer.from(type, 'ascii')
  const checksum = Buffer.alloc(4)
  checksum.writeUInt32BE(pngCrc(Buffer.concat([name, data])))
  const size = Buffer.alloc(4)
  size.writeUInt32BE(data.length)
  return Buffer.concat([size, name, data, checksum])
}

function syntheticSelectionPng(formula, seed) {
  const width = 620, height = 128, scale = 5
  const pixels = Buffer.alloc(width * height * 4, 255)
  const setPixel = (x, y, color) => {
    if (x < 0 || y < 0 || x >= width || y >= height) return
    const offset = (y * width + x) * 4
    pixels[offset] = color[0]; pixels[offset + 1] = color[1]
    pixels[offset + 2] = color[2]; pixels[offset + 3] = 255
  }
  let cursor = 54
  for (let index = 0; index < formula.length; index++) {
    const glyph = glyphs[formula[index]]
    assert.ok(glyph, 'synthetic handwritten selection contains an unsupported symbol')
    const lean = ((index + seed) % 3) - 1
    for (let row = 0; row < 7; row++) {
      for (let col = 0; col < 5; col++) {
        if (glyph[row][col] !== '1') continue
        const jitter = ((row * 7 + col * 3 + index + seed) % 3) - 1
        const left = cursor + col * scale + Math.floor((6 - row) * lean / 3) + jitter
        const top = 36 + row * scale + ((index + row + seed) % 2)
        for (let dy = 0; dy < scale + 1; dy++)
          for (let dx = 0; dx < scale + ((col + seed) % 2); dx++) setPixel(left + dx, top + dy, [34, 38, 42])
      }
    }
    cursor += 7 * scale + 8 + ((index + seed) % 2)
  }
  // Synthetic blue pencil oval highlights each selected equation.
  const centerX = cursor / 2 + 54, centerY = 56
  const radiusX = Math.min(cursor * 0.58, 290), radiusY = 38
  for (let step = 0; step < 720; step++) {
    const angle = step * Math.PI / 360
    const wobble = 1 + 0.025 * Math.sin(angle * 7 + seed)
    const x = Math.round(centerX + Math.cos(angle) * radiusX * wobble)
    const y = Math.round(centerY + Math.sin(angle) * radiusY * wobble)
    for (let thickness = -1; thickness <= 1; thickness++) setPixel(x + thickness, y, [53, 104, 182])
  }
  const scanlines = Buffer.alloc(height * (width * 4 + 1))
  for (let y = 0; y < height; y++)
    pixels.copy(scanlines, y * (width * 4 + 1) + 1, y * width * 4, (y + 1) * width * 4)
  const header = Buffer.alloc(13)
  header.writeUInt32BE(width, 0); header.writeUInt32BE(height, 4)
  header[8] = 8; header[9] = 6
  return Buffer.concat([
    Buffer.from('89504e470d0a1a0a', 'hex'),
    pngChunk('IHDR', header), pngChunk('IDAT', deflateSync(scanlines)), pngChunk('IEND', Buffer.alloc(0)),
  ])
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
      if (html.includes('id="pair-payload"')) return html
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

async function nextAutomaticMessage() {
  const deadline = Date.now() + 5000
  while (!nativeInbox.length && Date.now() < deadline)
    await new Promise(resolvePromise => setTimeout(resolvePromise, 25))
  failSafe(nativeInbox.length === 1, 'Expected precisely one authorized experiment in the session inbox')
  const message = nativeInbox.shift()
  failSafe(message.role === 'user' && message.id && message.content?.length, 'Invalid DSH host envelope')
  return { text: message.content.filter(block => block.type === 'text').map(block => block.text).join('\n') }
}

async function completeDshTurn(task, turn) {
  const draft = automatic ? await nextAutomaticMessage() : await provider.control(workspace, {
    session: session.id, owner, action: 'draft', id: task.remoteTaskId,
  })
  failSafe(draft.text.includes(task.remoteTaskId), 'DSH draft lost its task identity')
  const inputPath = draft.text.match(/Selected image path \(only user-selected crop\): ([^\n]+)/)?.[1]
  const outputPath = draft.text.match(/本任务的文件：\n([^\n]+result\.png)\n在本轮/)?.[1]
  failSafe(Boolean(inputPath && outputPath), 'DSH draft did not expose its crop and output paths')
  const crop = await readFile(inputPath)
  failSafe(crop.equals(task.selectionPng), `${task.title} draft used the wrong selection crop`)
  failSafe(!crop.equals(task.outputPng), `${task.title} reused its selection as the output drawing`)
  await writeFile(outputPath, task.outputPng)
  const answerImagePath = relative(workspace, outputPath).split(sep).join('/')
  activeAgent.status = 'running'
  emit('turn/start', { turn })
  emit('user/message', { source: { kind: 'user' }, content: [{ type: 'text', text: draft.text }] })
  emit('assistant/message', {
    turn,
    message: { content: [{ type: 'text', text: `${task.conclusion}\n![plot](${answerImagePath})` }] },
  })
  emit('turn/end', { turn, reason: { kind: 'completed' } })
  activeAgent.status = 'idle'
  notifyIdle?.({agent: activeAgent, status: 'idle'})
}

async function main() {
  await mkdir(workspace)
  await mkdir(dshHome)
  phase = 'load DSH drawing fixtures'
  const fixtureRoot = join(process.env.PADNOTE_DSH_FIXTURES || resolvedPlugin, 'test', 'fixtures', 'padnote')
  const minPngPath = join(fixtureRoot, 'minimum.png')
  const maxPngPath = join(fixtureRoot, 'maximum.png')
  const [minOutputPng, maxOutputPng] = await Promise.all([readFile(minPngPath), readFile(maxPngPath)])
  failSafe(!minOutputPng.equals(maxOutputPng), 'DSH drawing fixtures must be distinct')
  const minSelectionPath = join(root, 'selection-minimum.png')
  const maxSelectionPath = join(root, 'selection-maximum.png')
  const minSelectionPng = syntheticSelectionPng('y=(x-2)^2-1', 3)
  const maxSelectionPng = syntheticSelectionPng('y=-(x+1)^2+4', 8)
  await Promise.all([
    writeFile(minSelectionPath, minSelectionPng),
    writeFile(maxSelectionPath, maxSelectionPng),
  ])

  provider = createPadNoteProvider(dshData, {
    sessionFor: id => id === session.id ? session : null,
    agentFor: id => id === session.id ? activeAgent : undefined,
    onEvent: callback => {
      receiveEvent = callback
      return () => { if (receiveEvent === callback) receiveEvent = undefined }
    },
    onAgentStatus: callback => { notifyIdle = callback; return () => { notifyIdle = undefined } },
    onDispose: () => () => {},
  })
  const enabled = await provider.control(workspace, { session: session.id, owner, action: 'enable' })
  phase = 'start staged assistant'
  failSafe(typeof enabled.instance_id === 'string', 'Upstream DSH plugin did not enable a provider')

  const control = (action, fields = {}) => provider.control(workspace, {session: session.id, owner, action, ...fields})
  let pair, certificate, instanceId, csrf, adminUrl, adminOrigin
  if (standalone) {
    phase = 'open the packaged plugin and create a same-Wi-Fi QR'
    const status = (await control('lan-status')).status
    failSafe(status.addresses.length > 0, 'No private test interface available')
    const generated = await control('lan-pair', {address: status.addresses[0]})
    pair = generated.payload
    failSafe(generated.qr_svg?.includes('<svg'), 'Plugin did not produce a QR code')
    certificate = await readFile(join(dshData, 'padnote', 'lan', enabled.instance_id, 'lan-cert.pem'))
    instanceId = pair.instance_id
  } else {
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
    const serverHelper = join(import.meta.dirname, 'dsh_e2e_server.py')
    service = spawn(python, [serverHelper, '--stage', stage, '--state', state,
      '--admin-port', String(adminPort), '--api-port', String(apiPort), '--lan-port', String(lanPort)],
    { env, stdio: ['pipe', 'pipe', 'pipe'] })
    let assistantReadyLine = ''
    service.stdout.on('data', chunk => { assistantReadyLine = (assistantReadyLine + chunk).slice(-8192) })
    service.stderr.on('data', chunk => { serviceStderr = (serviceStderr + chunk).slice(-8192) })
    const readiness = await new Promise((resolvePromise, reject) => {
      const started = Date.now()
      const check = () => {
        const firstLineEnd = assistantReadyLine.indexOf('\n')
        if (firstLineEnd >= 0) {
          try { resolvePromise(JSON.parse(assistantReadyLine.slice(0, firstLineEnd))) }
          catch { reject(new Error('Staged assistant returned an invalid readiness record')) }
          return
        }
        if (service.exitCode !== null) {
          reject(new Error(`Staged assistant exited with code ${service.exitCode}`))
          return
        }
        if (Date.now() - started > 20000) {
          reject(new Error('Staged assistant did not become ready'))
          return
        }
        setTimeout(check, 100)
      }
      service.once('error', () => reject(new Error('Staged assistant could not be started')))
      check()
    })
    failSafe(readiness.status === 'ready', 'Staged assistant returned a non-ready status')
    adminUrl = readiness.admin_url
    adminOrigin = new URL(adminUrl).origin
    let html = await waitForAdmin(adminUrl, service)

    csrf = html.match(/name="csrf" value="([^"]+)"/)?.[1]
    instanceId = readiness.instance_id
    failSafe(Boolean(csrf && instanceId), 'DSH provider is not available in the staged assistant')
    const payloadText = html.match(/<textarea id="pair-payload"[^>]*>([\s\S]*?)<\/textarea>/)?.[1]
    failSafe(Boolean(payloadText), 'Assistant did not produce a pairing payload')
    pair = JSON.parse(decodeHtml(payloadText))
    failSafe(pair.url === readiness.device_url, 'Test pairing code does not target the staged assistant TLS endpoint')
    certificate = await readFile(join(state, 'lan-cert.pem'))
  }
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
  phase = 'submit a device pairing request'
  const pairRequest = jsonResult(await request(`${apiUrl}/pair/request`, {
    method: 'POST', agent: pinAgent,
    body: { code: pair.code, device_id: 'tablet-dsh-e2e', device_name: 'DSH E2E tablet' },
  }), 202, 'Pair request')
  if (standalone) {
    const pending = (await control('lan-status')).status
    failSafe(pending.requests.some(row => row.id === pairRequest.request_id), 'Plugin did not show the pairing request')
    await control('lan-approve', {request_id: pairRequest.request_id, approved: true, auto_dispatch: automatic})
  } else await request(`${adminUrl}admin/pair-requests/${pairRequest.request_id}/approve`, {
    method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded', origin: adminOrigin },
    body: formBody(automatic ? {csrf, dsh_dispatch:'auto'} : {csrf}),
  })
  phase = 'claim the approved device pairing'
  const claimed = jsonResult(await request(`${apiUrl}/pair/claim`, {
    method: 'POST', agent: pinAgent,
    body: { request_id: pairRequest.request_id, poll_token: pairRequest.poll_token },
  }), 200, 'Pair claim')
  if (standalone) instanceId = claimed.connections[0].instance_id
  const connection = claimed.connections.find(item => item.instance_id === instanceId)
  failSafe(Boolean(connection?.token), 'Pair claim did not return the DSH connection token')

  const authHeaders = { authorization: `Bearer ${connection.token}` }
  const capabilities = jsonResult(await request(`${apiUrl}/agents/${instanceId}/capabilities`, {
    headers: authHeaders, agent: pinAgent,
  }), 200, 'DSH capabilities')
  failSafe(capabilities.kind === 'dsh' && capabilities.features.selection_image_bundle === true,
    'Paired DSH capabilities do not advertise selection images')
  failSafe(capabilities.features.dsh_auto_dispatch === automatic, 'Granted mode differs from the computer decision')
  const runsUrl = `${apiUrl}/agents/${instanceId}/runs`

  phase = 'submit two selection tasks'
  const tasks = [
    { id: 'padnote-dsh-e2e-minimum', noteId: 'selection-minimum', revision: 4,
      title: 'Minimum point', input: 'Identify the minimum point shown in the selected graph.',
      conclusion: 'Minimum: (2, -1)', selectionPng: minSelectionPng,
      pngPath: minSelectionPath, outputPng: minOutputPng },
    { id: 'padnote-dsh-e2e-maximum', noteId: 'selection-maximum', revision: 11,
      title: 'Maximum point', input: 'Identify the maximum point shown in the selected graph.',
      conclusion: 'Maximum: (-1, 4)', selectionPng: maxSelectionPng,
      pngPath: maxSelectionPath, outputPng: maxOutputPng },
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

  // Complete in reverse order to catch any accidental "latest task" association.
  phase = 'simulate the two DSH task turns'
  if (automatic) {
    // A follow-up wakes the host natively; never use the desktop draft action here.
    await completeDshTurn(tasks[0], 1)
    await completeDshTurn(tasks[1], 2)
  } else {
    failSafe(nativeInbox.length === 0, 'A draft-only grant started work')
    await completeDshTurn(tasks[1], 1)
    await completeDshTurn(tasks[0], 2)
  }
  for (const task of tasks) {
    phase = `read ${task.title} result and image`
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
    failSafe(image.status === 200 && image.bytes.equals(task.outputPng), `${task.title} PNG bytes do not match`)
    failSafe(createHash('sha256').update(image.bytes).digest('hex') === createHash('sha256').update(task.outputPng).digest('hex'),
      `${task.title} PNG SHA-256 does not match its drawing fixture`)
    failSafe(result.artifacts[0].sha256 === createHash('sha256').update(task.outputPng).digest('hex'),
      `${task.title} artifact digest does not match its bytes`)
  }

  const retry = jsonResult(await request(runsUrl, {
    method: 'POST', agent: pinAgent,
    headers: { ...authHeaders, 'idempotency-key': tasks[0].id },
    body: tasks[0].body,
  }), 202, 'Same-ID retry')
  failSafe(retry.task_id === tasks[0].remoteTaskId && retry.status === 'completed',
    'Same-ID retry did not return the original completed DSH task')
  failSafe(nativeInbox.length === 0, 'Retry dispatched a second experiment')
  const hostState = await provider.control(workspace, { session: session.id, owner, action: 'status' })
  failSafe(hostState.tasks.length === 2, 'Same-ID retry created another DSH task')

  if (standalone) {
    phase = 'send a crop for a written experiment without requesting an image'
    const clientId = 'padnote-dsh-e2e-text'
    const input = 'Compare two sampling intervals and report the measured error.'
    const title = 'Sampling interval experiment'
    const bundle = makeBundle(minSelectionPath, 'experiment-note', 2, title, input)
    const experiment = jsonResult(await request(runsUrl, {
      method: 'POST', agent: pinAgent, headers: {...authHeaders, 'idempotency-key': clientId},
      body: {client_task_id: clientId, title, input, source: {note_id: 'experiment-note', note_revision: 2},
        required_capability: 'selection_image_bundle',
        bundle_base64: bundle.bundle_base64, bundle_sha256: bundle.bundle_sha256},
    }), 202, 'Submit a text experiment')
    const message = await nextAutomaticMessage()
    failSafe(message.text.includes(input) && !message.text.includes('result.png'), 'Unexpected image prompt for a text experiment')
    activeAgent.status = 'running'
    emit('turn/start', {turn: 3})
    emit('user/message', {source: {kind: 'user'}, content: [{type: 'text', text: message.text}]})
    emit('assistant/message', {turn: 3, message: {content: [{type: 'text', text: 'Synthetic result: errors 0.2 and 0.1.'}]}})
    emit('turn/end', {turn: 3, reason: {kind: 'completed'}})
    activeAgent.status = 'idle'
    notifyIdle?.({agent: activeAgent, status: 'idle'})
    const written = jsonResult(await request(`${runsUrl}/${experiment.task_id}`, {
      agent: pinAgent, headers: authHeaders,
    }), 200, 'Receive the written experiment')
    failSafe(written.status === 'completed' && written.source.note_id === 'experiment-note' &&
      written.output.includes('0.2 and 0.1') && !written.artifacts.length, 'Written experiment lost its source or result')
    phase = 'reopen the same DSH session and reuse the existing pairing'
    await control('close')
    const reopened = await control('enable')
    failSafe(reopened.instance_id === enabled.instance_id, 'Reopened session lost its identity')
    const status = (await control('lan-status')).status
    failSafe(status.active_address === new URL(pair.url).hostname && status.connections.length === 1 &&
      status.connections[0].auto_dispatch === automatic, 'Plugin did not restore the listener and authorization')
    const restored = jsonResult(await request(`${runsUrl}/${tasks[0].remoteTaskId}`, {
      headers: authHeaders, agent: pinAgent,
    }), 200, 'Read an earlier result after reopening the session')
    failSafe(restored.status === 'completed' && restored.source.note_id === tasks[0].noteId,
      'Reopened plugin lost the original result')
    await control('lan-revoke', {connection_id: status.connections[0].id})
  } else {
    const live = await request(`${adminUrl}admin/live`, { headers: { 'x-padnote-csrf': csrf } })
    failSafe(live.status === 200, 'Assistant live state could not be read for revocation')
    const connectionsHtml = JSON.parse(live.bytes.toString('utf8')).connections_html
    const connectionId = connectionsHtml.match(/action="\/admin\/connections\/([A-Za-z0-9_.:-]+)\/revoke"/)?.[1]
    failSafe(Boolean(connectionId), 'Paired connection is missing from the assistant state')
    await request(`${adminUrl}admin/connections/${connectionId}/revoke`, {
      method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded', origin: adminOrigin },
      body: formBody({ csrf }),
    })
  }
  phase = 'verify revoked device access'
  const revokedRead = await request(`${runsUrl}/${tasks[0].remoteTaskId}/artifacts/image`, {
    headers: authHeaders, agent: pinAgent,
  })
  failSafe(revokedRead.status === 401, 'Bridge token still worked after revocation')
  const afterRevoke = await provider.control(workspace, { session: session.id, owner, action: 'status' })
  failSafe(afterRevoke.devices.length === 0, 'DSH provider did not receive connection revocation')

  console.log(JSON.stringify({
    result: 'pass',
    transport: standalone ? 'packaged plugin embedded runtime' : 'staged assistant',
    dsh_plugin: 'DSH provider',
    dispatch: automatic ? 'authorized desktop inbox' : 'manual draft',
    device_transport: 'certificate-pinned TLS',
    paired_selection_tasks: tasks.length,
    same_id_retry: 'reused completed task',
    output_pngs: tasks.length,
    revoked: true,
  }))
}

try {
  await main()
} catch (error) {
  const type = typeof error?.name === 'string' ? error.name : 'Error'
  const safeDetail = error instanceof assert.AssertionError
    ? error.message
    : (error?.code === 'ENOENT' || error?.code === 'EACCES' || error?.code === 'EPERM')
      ? `fixture file access failed (${error.code})`
      : /^(?:E2E request timed out|Staged assistant exited with code \d+|Staged assistant did not become ready|Staged assistant returned an invalid readiness record|Staged assistant could not be started)$/.test(error?.message || '')
      ? error.message : ''
  const startupType = serviceStderr.match(/(?:^|\n)([A-Za-z][A-Za-z0-9_.]*(?:Error|Exception))(?::|$)/m)?.[1]
  console.error(`DSH E2E failed during ${phase} (${type}${startupType ? `; staged-process ${startupType}` : ''})${safeDetail ? `: ${safeDetail}` : ''}`)
  process.exitCode = 1
} finally {
  pinAgent?.destroy()
  provider?.dispose()
  if (service && service.exitCode === null) {
    service.stdin.write('stop\n')
    service.stdin.end()
    await Promise.race([
      new Promise(resolvePromise => service.once('close', resolvePromise)),
      new Promise(resolvePromise => setTimeout(resolvePromise, 3000)),
    ])
    if (service.exitCode === null) service.kill('SIGTERM')
  }
  await rm(root, { recursive: true, force: true })
}
