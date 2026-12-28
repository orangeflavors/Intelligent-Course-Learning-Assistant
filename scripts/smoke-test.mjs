#!/usr/bin/env node
/**
 * ICLA 端到端冒烟测试（真实 HTTP + SSE）。
 *
 * 前置：后端已启动，且演示数据已载入（release/icla.jar 首次启动会自动载入 V3 演示种子）。
 * 用法：
 *   node scripts/smoke-test.mjs
 *   ICLA_BASE_URL=http://127.0.0.1:8090 node scripts/smoke-test.mjs
 *
 * 脚本会：
 *  - 验证登录、刷新轮换/宽限、登出撤销、角色边界；
 *  - 验证独立检索、来源原文与无效筛选；
 *  - 创建临时测试知识库并上传 TXT 资料，完整走 E2→解析→E8→ETag 冲突→E9→F1→撤回/恢复→E14→D4；
 *  - 创建临时学生问答会话，验证 G1→G7→SSE→G8→G12→G5→G6，以及错权、管理员越界、教师读学生会话拒绝；
 *  - 验证管理端健康摘要、审计与平台任务字段边界。
 *
 * 脚本会清理自己创建的会话、资料与空知识库；不会修改演示课程/演示资料/邀请码。
 */
import crypto from 'node:crypto'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const ROOT = path.resolve(__dirname, '..')
const BASE = (process.env.ICLA_BASE_URL || 'http://127.0.0.1:8090').replace(/\/$/, '')
const ORIGIN = new URL(BASE).origin
const PASSWORD = process.env.ICLA_DEMO_PASSWORD || 'Study123!'
const STAMP = Date.now().toString(36)
const SMOKE_TOKEN = `ICLA_SMOKE_${STAMP}`

let passed = 0
let failed = 0
const failures = []
const notes = []

function ok(condition, label, extra = '') {
  if (condition) {
    passed += 1
    console.log(`  ✓ ${label}${extra ? ` — ${extra}` : ''}`)
    return true
  }
  failed += 1
  failures.push(`${label}${extra ? ` — ${extra}` : ''}`)
  console.log(`  ✗ ${label}${extra ? ` — ${extra}` : ''}`)
  return false
}
function section(title) {
  console.log(`\n▶ ${title}`)
}
function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms))
}
function key() {
  return `smoke-${crypto.randomUUID()}`
}
function check(condition, message) {
  if (!condition) throw new Error(message || '断言失败')
}
function cpLength(s) {
  return Array.from(s || '').length
}

class HttpError extends Error {
  constructor(method, urlPath, status, data) {
    super(`${method} ${urlPath} -> ${status} ${data?.code || ''} ${data?.message || ''}`)
    this.status = status
    this.code = data?.code
    this.data = data
    this.method = method
    this.urlPath = urlPath
  }
}

async function request(method, urlPath, { token, body, headers = {}, form, redirect = 'manual', raw = false } = {}) {
  const h = { Accept: 'application/json', Origin: ORIGIN, ...headers }
  if (token) h.Authorization = `Bearer ${token}`
  let payload
  if (form) payload = form
  else if (body !== undefined) {
    h['Content-Type'] = 'application/json; charset=utf-8'
    payload = JSON.stringify(body)
  }
  let res
  try {
    res = await fetch(BASE + urlPath, { method, headers: h, body: payload, redirect })
  } catch (err) {
    throw new Error(`无法连接 ${BASE}: ${err?.message || err}`)
  }
  if (raw) return res
  const text = await res.text()
  let data = null
  try {
    data = text ? JSON.parse(text) : null
  } catch {
    data = text
  }
  if (!res.ok) throw new HttpError(method, urlPath, res.status, data)
  return { status: res.status, data, headers: res.headers }
}

async function expectError(label, fn, status, code) {
  try {
    await fn()
    ok(false, label, `期望 ${status} ${code || ''}，却成功`)
    return null
  } catch (err) {
    if (!(err instanceof HttpError)) {
      ok(false, label, err.message)
      return null
    }
    const statusOk = Array.isArray(status) ? status.includes(err.status) : err.status === status
    const codeOk = !code || err.code === code
    ok(statusOk && codeOk, label, `HTTP ${err.status} ${err.code || ''}`)
    return err
  }
}

async function login(username, password = PASSWORD, { withCookie = false } = {}) {
  const h = { Origin: ORIGIN }
  const res = await fetch(`${BASE}/api/v1/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json; charset=utf-8', ...h },
    body: JSON.stringify({ username, password }),
  })
  const data = await res.json().catch(() => null)
  if (!res.ok) throw new HttpError('POST', '/api/v1/auth/login', res.status, data)
  let cookie = null
  if (withCookie) {
    const setCookies = typeof res.headers.getSetCookie === 'function' ? res.headers.getSetCookie() : [res.headers.get('set-cookie')].filter(Boolean)
    const first = setCookies[0] || ''
    cookie = first.split(';')[0]
  }
  return { ...data, cookie }
}

/* ---------------------------- SSE frame helpers --------------------------- */

function parseSseFrame(frame) {
  let event = 'message'
  let id = ''
  const dataLines = []
  for (const line of frame.replace(/\r\n/g, '\n').split('\n')) {
    if (!line || line.startsWith(':')) continue
    if (line.startsWith('event:')) event = line.slice(6).trim()
    else if (line.startsWith('id:')) id = line.slice(3).trim()
    else if (line.startsWith('data:')) dataLines.push(line.slice(5).trimStart())
  }
  if (!dataLines.length) return null
  let data = null
  try {
    data = JSON.parse(dataLines.join('\n'))
  } catch {
    return null
  }
  return { event, id: id || (data?.seq != null ? String(data.seq) : ''), data }
}

async function streamCollect(attemptId, token, { afterSeq = 0, timeoutMs = 60000, stopAfterFirstDelta = false, onFirstDelta } = {}) {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeoutMs)
  const frames = []
  let status = 0
  let contentType = ''
  try {
    const res = await fetch(`${BASE}/api/v1/qa/attempts/${attemptId}/stream?afterSeq=${afterSeq}`, {
      headers: { Authorization: `Bearer ${token}`, Accept: 'text/event-stream', Origin: ORIGIN },
      signal: controller.signal,
    })
    status = res.status
    contentType = res.headers.get('content-type') || ''
    if (!res.ok || !res.body) {
      const text = await res.text().catch(() => '')
      let data = null
      try { data = JSON.parse(text) } catch {}
      throw new HttpError('GET', `/api/v1/qa/attempts/${attemptId}/stream`, res.status, data)
    }
    const reader = res.body.getReader()
    const decoder = new TextDecoder('utf-8')
    let buffer = ''
    let stopped = false
    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      buffer = buffer.replace(/\r\n/g, '\n')
      let boundary
      while ((boundary = buffer.indexOf('\n\n')) >= 0) {
        const rawFrame = buffer.slice(0, boundary)
        buffer = buffer.slice(boundary + 2)
        const parsed = parseSseFrame(rawFrame)
        if (!parsed) continue
        frames.push(parsed)
        if (stopAfterFirstDelta && !stopped && parsed.event === 'answer.delta') {
          stopped = true
          if (onFirstDelta) await onFirstDelta(parsed)
        }
        if (['attempt.completed', 'attempt.stopped', 'attempt.failed', 'stream.reset'].includes(parsed.event)) {
          await reader.cancel().catch(() => {})
          return { status, contentType, frames }
        }
      }
    }
    return { status, contentType, frames }
  } catch (err) {
    if (err?.name === 'AbortError') throw new Error(`SSE 超时（${timeoutMs}ms）`)
    throw err
  } finally {
    clearTimeout(timer)
    controller.abort()
  }
}

async function waitVersion(token, versionId, timeoutMs = 45000) {
  const deadline = Date.now() + timeoutMs
  let last = null
  while (Date.now() < deadline) {
    last = (await request('GET', `/api/v1/versions/${versionId}`, { token })).data
    if (['PENDING_PUBLISH', 'FAILED', 'PUBLISHED', 'SUPERSEDED', 'CANCELLED'].includes(last.status)) return last
    await sleep(200)
  }
  throw new Error(`版本 ${versionId} 处理超时（最后状态 ${last?.status}）`)
}

async function main() {
  console.log(`ICLA 冒烟测试 · ${BASE} · ${new Date().toISOString()}`)
  console.log(`唯一测试标记：${SMOKE_TOKEN}`)

  /* ------------------------------- 1. Auth ------------------------------ */
  section('1. 认证、刷新轮换与角色边界')
  await expectError('错误密码登录 → 401 AUTH_INVALID_CREDENTIALS', () => login('student', 'WrongPassword1'), 401, 'AUTH_INVALID_CREDENTIALS')
  await expectError('跨源登录 → 403 FORBIDDEN', async () => {
    const res = await fetch(`${BASE}/api/v1/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Origin: 'https://evil.example' },
      body: JSON.stringify({ username: 'student', password: PASSWORD }),
    })
    const data = await res.json().catch(() => ({}))
    throw new HttpError('POST', '/api/v1/auth/login', res.status, data)
  }, 403, 'FORBIDDEN')

  const adminLogin = await login('admin', PASSWORD, { withCookie: true })
  const studentLogin = await login('student', PASSWORD, { withCookie: true })
  const teacherLogin = await login('teacher', PASSWORD)
  let adminToken = adminLogin.accessToken
  let studentToken = studentLogin.accessToken
  const teacherToken = teacherLogin.accessToken
  ok(!!adminToken && adminLogin.user.platformRole === 'ADMIN', '管理员登录成功')
  ok(!!studentToken && studentLogin.user.platformRole === 'STUDENT', '学生登录成功')
  ok(!!teacherToken && teacherLogin.user.platformRole === 'TEACHER', '教师登录成功')
  ok(adminLogin.expiresIn === 900, 'access token 有效期 900s')

  const me = (await request('GET', '/api/v1/auth/me', { token: studentToken })).data
  ok(me.username === 'student' && !('passwordHash' in me), 'GET /auth/me 仅返回 UserSummary')

  // Refresh rotation + grace race
  if (studentLogin.cookie) {
    const rev = await fetch(`${BASE}/api/v1/auth/refresh`, {
      method: 'POST',
      headers: { Origin: ORIGIN, Cookie: studentLogin.cookie },
    })
    const revData = await rev.json().catch(() => ({}))
    ok(rev.status === 200 && !!revData.accessToken, '刷新令牌轮换成功')
    const setCookies = typeof rev.headers.getSetCookie === 'function' ? rev.headers.getSetCookie() : [rev.headers.get('set-cookie')].filter(Boolean)
    const newCookie = (setCookies[0] || '').split(';')[0]
    ok(newCookie && newCookie !== studentLogin.cookie, '服务端下发了新的刷新 Cookie')
    if (revData.accessToken) studentToken = revData.accessToken
    if (newCookie) {
      const race = await fetch(`${BASE}/api/v1/auth/refresh`, {
        method: 'POST',
        headers: { Origin: ORIGIN, Cookie: studentLogin.cookie },
      })
      const raceData = await race.json().catch(() => ({}))
      ok(race.status === 409 && raceData.code === 'REFRESH_RACE', '30 秒宽限期内重用旧刷新令牌 → 409 REFRESH_RACE')
      const next = await fetch(`${BASE}/api/v1/auth/refresh`, {
        method: 'POST',
        headers: { Origin: ORIGIN, Cookie: newCookie },
      })
      const nextData = await next.json().catch(() => ({}))
      ok(next.status === 200 && !!nextData.accessToken, '新刷新 Cookie 继续轮换成功')
      if (nextData.accessToken) studentToken = nextData.accessToken
    }
  } else {
    notes.push('登录响应未解析到 Set-Cookie，跳过刷新轮换断言（可能由代理剥离）')
  }

  // Logout revocation with a throwaway account login (student2)
  const throwaway = await login('student2', PASSWORD, { withCookie: true })
  const logout = await fetch(`${BASE}/api/v1/auth/logout`, {
    method: 'POST',
    headers: { Origin: ORIGIN, Authorization: `Bearer ${throwaway.accessToken}` },
  })
  ok(logout.status === 204, '退出登录 → 204')
  await expectError('登出后旧 access token → 401 AUTH_SESSION_REVOKED', () => request('GET', '/api/v1/auth/me', { token: throwaway.accessToken }), 401, 'AUTH_SESSION_REVOKED')

  await expectError('未认证访问受保护接口 → 401', () => request('GET', '/api/v1/courses'), 401)
  await expectError('学生访问管理端 → 403 FORBIDDEN', () => request('GET', '/api/v1/admin/users', { token: studentToken }), 403, 'FORBIDDEN')
  await expectError('管理员访问课程内容 → 403 FORBIDDEN', () => request('GET', '/api/v1/courses', { token: adminToken }), 403, 'FORBIDDEN')

  /* ------------------------------ 2. Courses ---------------------------- */
  section('2. 课程、角色视图与防枚举')
  const adminCourses = (await request('GET', '/api/v1/admin/courses?page=1&pageSize=100', { token: adminToken })).data
  ok(adminCourses.items.length >= 7, `管理端课程元数据 ${adminCourses.items.length} 门`)
  const aiCourse = adminCourses.items.find((c) => c.name === '人工智能导论')
  ok(!!aiCourse, '演示课程「人工智能导论」存在（用于邀请码加入）')
  const studentCourses = (await request('GET', '/api/v1/courses?page=1&pageSize=100', { token: studentToken })).data
  const netCourse = studentCourses.items.find((c) => c.name === '计算机网络')
  const dbCourse = studentCourses.items.find((c) => c.name === '数据库原理')
  const seCourse = studentCourses.items.find((c) => c.name === '软件工程')
  const dsCourse = studentCourses.items.find((c) => c.name === '数据结构')
  ok(!!netCourse && !!dbCourse && !!seCourse && !!dsCourse, '学生可见已加入的演示课程')
  ok(!studentCourses.items.some((c) => c.id === aiCourse?.id), '学生课程列表不包含未加入的课程')
  const teacherCourses = (await request('GET', '/api/v1/courses?page=1&pageSize=100', { token: teacherToken })).data
  ok(teacherCourses.items.every((c) => c.memberRole === 'TEACHER'), '教师课程视图 memberRole=TEACHER 且仅本人课程')
  if (aiCourse) {
    await expectError('学生访问未加入课程 → 404 RESOURCE_NOT_FOUND', () => request('GET', `/api/v1/courses/${aiCourse.id}`, { token: studentToken }), 404, 'RESOURCE_NOT_FOUND')
    await expectError('非负责教师读取他课摘要 → 404 RESOURCE_NOT_FOUND', () => request('GET', `/api/v1/courses/${aiCourse.id}`, { token: teacherToken }), 404, 'RESOURCE_NOT_FOUND')
  }
  const netSummary = (await request('GET', `/api/v1/courses/${netCourse.id}`, { token: studentToken })).data
  ok(netSummary.memberRole === 'STUDENT' && netSummary.status === 'ACTIVE', '课程摘要返回学生身份与状态')
  ok(!('draftVersion' in netSummary) && !('materialCount' in netSummary), '学生课程摘要不含未发布统计')

  const kbs = (await request('GET', `/api/v1/courses/${netCourse.id}/knowledge-bases`, { token: studentToken })).data.items
  ok(kbs.length >= 1, `计算机网络知识库 ${kbs.length} 个`)
  const allKbIds = kbs.map((k) => k.id)

  /* ------------------------------ 3. Search ----------------------------- */
  section('3. 独立检索与来源原文')
  const searchRes = await request('POST', `/api/v1/courses/${netCourse.id}/search`, {
    token: studentToken,
    body: { query: 'TCP 为什么需要三次握手？', page: 1, pageSize: 10 },
  })
  const sr = searchRes.data
  ok(sr.query === 'TCP 为什么需要三次握手？', '检索响应 query 原样回显')
  ok(Array.isArray(sr.items) && sr.items.length > 0, `检索命中 ${sr.items?.length} 条`)
  ok(sr.degraded === false && sr.degradedModes.length === 0, '本地双路检索正常，degraded=false')
  ok(!('total' in sr) && !('score' in (sr.items?.[0] || {})), '检索响应不返回 total 或数值分数')
  const first = sr.items[0]
  ok(first && first.materialTitle && first.locatorLabel && first.snippet, '结果包含资料标题、定位标签与片段')
  ok(cpLength(first.snippet) <= 240, `片段长度 ≤240 码点（${cpLength(first.snippet)}）`)
  ok(first.highlights.every((h) => h.start >= 0 && h.end > h.start && h.end <= cpLength(first.snippet)), '高亮区间位于片段码点范围内')
  let firstSource = null
  if (first) {
    const srcRes = await request('GET', `/api/v1/courses/${netCourse.id}/search/sources/${first.chunkId}`, { token: studentToken })
    firstSource = srcRes.data
    ok(firstSource.chunkId === first.chunkId && firstSource.content.length > 0, 'F2 来源原文返回完整内容')
    ok(firstSource.version && firstSource.version.versionNo >= 1, 'F2 返回当前生效版本信息')
    ok(firstSource.contentLength === cpLength(firstSource.content), 'F2 contentLength 与码点数一致')
    ok(Array.isArray(firstSource.context.before) && Array.isArray(firstSource.context.after), 'F2 返回前后上下文结构')
    await expectError('F2 未知片段 → 404 RESOURCE_NOT_FOUND', () => request('GET', `/api/v1/courses/${netCourse.id}/search/sources/${crypto.randomUUID()}`, { token: studentToken }), 404, 'RESOURCE_NOT_FOUND')
  }
  await expectError('无效知识库筛选 → 422 SEARCH_FILTER_INVALID', () => request('POST', `/api/v1/courses/${netCourse.id}/search`, {
    token: studentToken, body: { query: 'TCP', kbIds: [crypto.randomUUID()] },
  }), 422, 'SEARCH_FILTER_INVALID')
  await expectError('超长查询 → 422 VALIDATION_FAILED', () => request('POST', `/api/v1/courses/${netCourse.id}/search`, {
    token: studentToken, body: { query: '查'.repeat(301) },
  }), 422, 'VALIDATION_FAILED')
  await expectError('未知字段 → 422 VALIDATION_FAILED', () => request('POST', `/api/v1/courses/${netCourse.id}/search`, {
    token: studentToken, body: { query: 'TCP', unknownField: true },
  }), 422, 'VALIDATION_FAILED')
  const emptySearch = (await request('POST', `/api/v1/courses/${netCourse.id}/search`, {
    token: studentToken, body: { query: 'zzzzqqqxxxxvvvv', fileTypes: ['TXT'] },
  })).data
  ok(emptySearch.items.length === 0 && emptySearch.notice, '正常无匹配返回 200 空结果并给出提示')

  /* ------------------------------- 4. QA -------------------------------- */
  section('4. 问答会话、SSE、引用、改名与删除')
  const session = (await request('POST', `/api/v1/courses/${netCourse.id}/qa/sessions`, {
    token: studentToken,
    headers: { 'Idempotency-Key': key() },
    body: { knowledgeBaseIds: allKbIds },
  })).data
  ok(!!session.id && session.title === '新会话' && session.scopeStatus === 'VALID', 'G1 创建会话成功，范围 VALID')
  const question = 'TCP 为什么需要三次握手？'
  const accepted = (await request('POST', `/api/v1/qa/sessions/${session.id}/turns`, {
    token: studentToken,
    headers: { 'Idempotency-Key': key() },
    body: { question },
  })).data
  ok(accepted.status === 'ACCEPTED' && accepted.stage === 'QUEUED' && accepted.attemptNo === 1, 'G7 返回 202 AttemptAccepted')
  ok(accepted.streamUrl === `/api/v1/qa/attempts/${accepted.attemptId}/stream`, 'streamUrl 正确')

  const stream = await streamCollect(accepted.attemptId, studentToken)
  ok(stream.status === 200 && stream.contentType.includes('text/event-stream'), 'G9 SSE 响应 200 text/event-stream')
  const evTypes = stream.frames.map((f) => f.event)
  ok(evTypes.includes('attempt.accepted'), 'SSE 含 attempt.accepted')
  ok(evTypes.includes('stage.changed'), 'SSE 含 stage.changed')
  ok(evTypes.includes('answer.delta'), 'SSE 含 answer.delta 增量')
  ok(evTypes.includes('attempt.completed'), 'SSE 含唯一成功终态 attempt.completed')
  const seqs = stream.frames.filter((f) => f.data?.seq != null).map((f) => f.data.seq)
  ok(seqs.every((s, i) => i === 0 ? s === 1 : s === seqs[i - 1] + 1), 'SSE seq 从 1 连续递增')
  const terminalFrame = stream.frames.find((f) => f.event === 'attempt.completed')
  const terminal = terminalFrame?.data?.attempt
  ok(terminal && terminal.status === 'COMPLETED' && terminal.stage === 'DONE', '终态 attempt.status=COMPLETED/stage=DONE')
  ok(terminal?.resultType === 'GROUNDED', `演示问题返回 GROUNDED（实际 ${terminal?.resultType}）`)
  ok(terminal?.answer?.markdown?.includes('AI 依据课程资料生成'), '回答包含 AI 依据课程资料生成声明')
  ok(terminal?.answer?.citations?.length > 0, `回答包含 ${terminal?.answer?.citations?.length} 条引用`)
  ok(terminal?.answer?.citations?.every((c, i) => c.refNo === i + 1), '来源按首次出现顺序编号 1..m')
  const markdown = terminal?.answer?.markdown || ''
  const refsInText = [...new Set([...markdown.matchAll(/\[(\d+)\]/g)].map((m) => Number(m[1])))].sort((a, b) => a - b)
  ok(JSON.stringify(refsInText) === JSON.stringify(terminal.answer.citations.map((c) => c.refNo)), '正文引用编号与 citations 一一对应')
  ok(!/\[\[C\d+\]\]/.test(markdown), '终态正文不残留内部证据标签')

  const attemptDetail = (await request('GET', `/api/v1/qa/attempts/${accepted.attemptId}`, { token: studentToken })).data
  ok(attemptDetail.status === 'COMPLETED' && attemptDetail.answer?.markdown === markdown, 'G8 终态与 SSE 终态一致')
  ok(attemptDetail.visibility === 'VISIBLE' && attemptDetail.retryable === false, 'G8 可见性 VISIBLE，COMPLETED 不可重试')

  if (terminal?.answer?.citations?.length) {
    const cite = terminal.answer.citations[0]
    const detail = (await request('GET', `/api/v1/citations/${cite.citationId}`, { token: studentToken })).data
    ok(detail.availability === 'AVAILABLE' && detail.quote?.text?.length > 0, 'G12 打开引用返回原文摘录')
    ok(detail.material?.title === cite.title && detail.version?.versionNo === cite.versionNo, 'G12 标题/版本与引用摘要一致')
    ok(['CURRENT', 'HISTORICAL'].includes(detail.version?.relation), 'G12 返回版本关系')
    ok(detail.locatorLabel && detail.locator, 'G12 返回定位器')
    ok(typeof detail.quote?.truncated === 'boolean', 'G12 标明引文是否截断')
  }

  // Cross-user and admin privacy checks
  await expectError('教师读取学生会话 → 404 QA_SESSION_NOT_FOUND', () => request('GET', `/api/v1/qa/sessions/${session.id}`, { token: teacherToken }), 404, 'QA_SESSION_NOT_FOUND')
  await expectError('管理员读取学生会话 → 403 FORBIDDEN', () => request('GET', `/api/v1/qa/sessions/${session.id}`, { token: adminToken }), 403, 'FORBIDDEN')
  await expectError('其他学生打开会话 → 404 QA_SESSION_NOT_FOUND', async () => {
    const other = await login('student2', PASSWORD)
    return request('GET', `/api/v1/qa/sessions/${session.id}`, { token: other.accessToken })
  }, 404, 'QA_SESSION_NOT_FOUND')

  // Turns / list / rename
  const turns = (await request('GET', `/api/v1/qa/sessions/${session.id}/turns?limit=20`, { token: studentToken })).data
  ok(turns.items.length === 1 && turns.items[0].question === question, 'G4 轮次列表回放问题')
  ok(turns.items[0].latestAttempt.status === 'COMPLETED', 'G4 latestAttempt 反映终态')
  ok(!turns.items[0].latestAttempt.answer && turns.items[0].latestAttempt.resultType === 'GROUNDED', 'G4 不返回回答正文，仅摘要')
  const sessions = (await request('GET', `/api/v1/courses/${netCourse.id}/qa/sessions?limit=50`, { token: studentToken })).data
  ok(sessions.items.some((s) => s.id === session.id), 'G2 我的会话列表包含新会话')

  const renamed = (await request('PATCH', `/api/v1/qa/sessions/${session.id}`, {
    token: studentToken, headers: { 'Idempotency-Key': key() }, body: { title: `冒烟测试会话 ${STAMP}` },
  })).data
  ok(renamed.title === `冒烟测试会话 ${STAMP}` && renamed.titleSource === 'USER', 'G5 修改会话标题成功')

  await expectError('G11 对 COMPLETED 尝试重试 → 409 QA_NOT_RETRYABLE', () => request('POST', `/api/v1/qa/turns/${accepted.turnId}/retry`, {
    token: studentToken, headers: { 'Idempotency-Key': key() }, body: { previousAttemptId: accepted.attemptId },
  }), 409, 'QA_NOT_RETRYABLE')
  const stopDone = (await request('POST', `/api/v1/qa/attempts/${accepted.attemptId}/stop`, { token: studentToken })).data
  ok(stopDone.status === 'COMPLETED', 'G10 对已完成尝试停止：自然幂等，不改变终态')

  // SSE reconnect after terminal: replay from 0, then ALREADY_TERMINAL reset at last seq
  const replay = await streamCollect(accepted.attemptId, studentToken, { afterSeq: 0, timeoutMs: 20000 })
  ok(replay.frames.some((f) => f.event === 'attempt.completed'), 'G9 终态后 afterSeq=0 可重放完整事件')
  const lastSeq = Math.max(...replay.frames.filter((f) => f.data?.seq != null).map((f) => f.data.seq))
  const reset = await streamCollect(accepted.attemptId, studentToken, { afterSeq: lastSeq, timeoutMs: 10000 })
  ok(reset.frames.some((f) => f.event === 'stream.reset' && f.data?.reason === 'ALREADY_TERMINAL'), 'G9 afterSeq=终态序号 → stream.reset(ALREADY_TERMINAL)')

  // Delete session with confirmation + idempotency
  await expectError('G6 缺少确认头 → 400 CONFIRMATION_REQUIRED', () => request('DELETE', `/api/v1/qa/sessions/${session.id}`, {
    token: studentToken, headers: { 'Idempotency-Key': key() },
  }), 400, 'CONFIRMATION_REQUIRED')
  const delKey = key()
  const del1 = await fetch(`${BASE}/api/v1/qa/sessions/${session.id}`, {
    method: 'DELETE', headers: { Authorization: `Bearer ${studentToken}`, Origin: ORIGIN, 'Idempotency-Key': delKey, 'X-Confirm-Resource': session.id },
  })
  ok(del1.status === 204, 'G6 确认删除会话 → 204')
  const delReplay = await fetch(`${BASE}/api/v1/qa/sessions/${session.id}`, {
    method: 'DELETE', headers: { Authorization: `Bearer ${studentToken}`, Origin: ORIGIN, 'Idempotency-Key': delKey, 'X-Confirm-Resource': session.id },
  })
  ok(delReplay.status === 204 && delReplay.headers.get('idempotency-replayed') === 'true', 'G6 同键重放 → 204 且带 Idempotency-Replayed')
  await expectError('删除后直达会话 → 404 QA_SESSION_NOT_FOUND', () => request('GET', `/api/v1/qa/sessions/${session.id}`, { token: studentToken }), 404, 'QA_SESSION_NOT_FOUND')

  /* ------------------------ 5. Teacher upload flow ---------------------- */
  section('5. 教师上传 → 解析 → 预览 → 发布 → 检索 → 撤回/恢复 → 删除')
  const tempKb = (await request('POST', `/api/v1/courses/${netCourse.id}/knowledge-bases`, {
    token: teacherToken,
    headers: { 'Idempotency-Key': key() },
    body: { name: `冒烟测试知识库 ${STAMP}`, description: '自动化冒烟测试临时知识库' },
  })).data
  ok(!!tempKb.id && tempKb.materialCount === 0, 'D2 创建临时知识库')
  const tempTitle = `冒烟测试讲义 ${STAMP}`
  const content = [
    `# 冒烟测试讲义 ${STAMP}`,
    '',
    '## 测试标记',
    `${SMOKE_TOKEN} 是本次自动化冒烟测试的唯一标记。该资料用于验证上传、解析、预览、发布、检索、撤回、恢复与永久删除的完整闭环。`,
    '',
    '## 解析定位',
    '本段用于验证行号定位与来源原文上下文。课程资料只有经过教师确认发布后，才会进入学生检索范围。',
    '',
  ].join('\n')
  const form = new FormData()
  form.append('kbId', tempKb.id)
  form.append('title', tempTitle)
  form.append('allowDuplicateTitle', 'false')
  form.append('file', new Blob([Buffer.from(content, 'utf8')], { type: 'text/plain' }), `smoke-${STAMP}.txt`)
  const upload = (await request('POST', `/api/v1/courses/${netCourse.id}/materials`, {
    token: teacherToken, headers: { 'Idempotency-Key': key() }, form,
  })).data
  ok(upload.reused === false && upload.material?.id && upload.version?.id, 'E2 上传 TXT 成功，返回 material/version/task')
  const tempVersionId = upload.version.id
  const tempMaterialId = upload.material.id
  const ready = await waitVersion(teacherToken, tempVersionId)
  ok(ready.status === 'PENDING_PUBLISH', `异步入库完成，版本进入 PENDING_PUBLISH（实际 ${ready.status}）`)
  ok(ready.chunkCount >= 1, `解析分段 ${ready.chunkCount} 个`)

  const previewRes = await request('GET', `/api/v1/versions/${tempVersionId}/preview?page=1&pageSize=20`, { token: teacherToken })
  const preview = previewRes.data
  const etag = previewRes.headers.get('etag')
  ok(!!etag && /^"pv1-[0-9a-f]{32}"$/.test(etag), `E8 返回强 ETag（${etag}）`)
  ok(preview.chunks?.items?.length === ready.chunkCount, 'E8 预览返回全部片段')
  ok(preview.chunks.items.some((c) => c.text.includes(SMOKE_TOKEN)), '预览片段包含上传正文')
  ok(Array.isArray(preview.warnings) && typeof preview.canPublish === 'boolean', 'E8 返回 warnings 与 canPublish')

  // Publish without If-Match -> 400; wrong ETag -> 409 STALE_PREVIEW; correct -> 200
  await expectError('E9 缺少 If-Match → 400 VALIDATION_FAILED', () => request('POST', `/api/v1/versions/${tempVersionId}/publish`, {
    token: teacherToken, headers: { 'Idempotency-Key': key() }, body: { acknowledgeWarnings: true },
  }), 400, 'VALIDATION_FAILED')
  await expectError('E9 陈旧 ETag → 409 STALE_PREVIEW', () => request('POST', `/api/v1/versions/${tempVersionId}/publish`, {
    token: teacherToken, headers: { 'Idempotency-Key': key(), 'If-Match': `"pv1-${'0'.repeat(32)}"` }, body: { acknowledgeWarnings: true },
  }), 409, 'STALE_PREVIEW')
  const published = (await request('POST', `/api/v1/versions/${tempVersionId}/publish`, {
    token: teacherToken, headers: { 'Idempotency-Key': key(), 'If-Match': etag }, body: { acknowledgeWarnings: true },
  })).data
  ok(published.version?.status === 'PUBLISHED' && published.material?.status === 'PUBLISHED', 'E9 条件发布成功')
  ok(published.material?.effectiveVersion?.id === tempVersionId, '资料 effectiveVersion 指向新版本')

  const searchUploaded = (await request('POST', `/api/v1/courses/${netCourse.id}/search`, {
    token: studentToken, body: { query: SMOKE_TOKEN, page: 1, pageSize: 10 },
  })).data
  ok(searchUploaded.items.some((i) => i.materialId === tempMaterialId), '发布后学生 F1 可检索到新资料')
  ok(searchUploaded.items.every((i) => i.materialId === tempMaterialId || i.snippet.includes(SMOKE_TOKEN)), '检索命中的是新发布资料')
  const tasksPublished = (await request('GET', `/api/v1/courses/${netCourse.id}/tasks?page=1&pageSize=20`, { token: teacherToken })).data
  ok(tasksPublished.items.some((t) => t.versionId === tempVersionId && t.status === 'SUCCEEDED'), 'E15 本课任务列表包含本次上传任务')

  // Student must not see drafts: seed draft in 数据结构
  const dsKbs = (await request('GET', `/api/v1/courses/${dsCourse.id}/knowledge-bases`, { token: teacherToken })).data.items
  const teacherDsMaterials = (await request('GET', `/api/v1/courses/${dsCourse.id}/materials?page=1&pageSize=100`, { token: teacherToken })).data.items
  const draftMaterial = teacherDsMaterials.find((m) => m.title === '图算法补充讲义')
  if (draftMaterial) {
    ok(draftMaterial.status === 'UNPUBLISHED' && !!draftMaterial.draftVersion, '演示草稿资料存在且未发布')
    const studentDsMaterials = (await request('GET', `/api/v1/courses/${dsCourse.id}/materials?page=1&pageSize=100`, { token: studentToken })).data.items
    ok(!studentDsMaterials.some((m) => m.id === draftMaterial.id), '学生 E1 目录不包含教师草稿')
    await expectError('学生读取草稿详情 → 404 MATERIAL_NOT_FOUND', () => request('GET', `/api/v1/materials/${draftMaterial.id}`, { token: studentToken }), 404, 'MATERIAL_NOT_FOUND')
    await expectError('学生访问教师版本预览接口 → 403 FORBIDDEN', () => request('GET', `/api/v1/versions/${draftMaterial.draftVersion.id}/preview`, { token: studentToken }), 403, 'FORBIDDEN')
    const dsSearch = (await request('POST', `/api/v1/courses/${dsCourse.id}/search`, { token: studentToken, body: { query: 'Dijkstra 最短路径' } })).data
    ok(!dsSearch.items.some((i) => i.materialId === draftMaterial.id), '学生 F1 不命中未发布草稿')
  } else {
    notes.push('未找到演示草稿「图算法补充讲义」，跳过草稿隔离断言')
  }

  // Withdraw -> hidden; restore -> visible
  const withdrawn = (await request('POST', `/api/v1/materials/${tempMaterialId}/withdraw`, {
    token: teacherToken, headers: { 'Idempotency-Key': key() },
  })).data
  ok(withdrawn.material?.status === 'WITHDRAWN', 'E12 撤回资料成功')
  const searchWithdrawn = (await request('POST', `/api/v1/courses/${netCourse.id}/search`, {
    token: studentToken, body: { query: SMOKE_TOKEN, page: 1, pageSize: 10 },
  })).data
  ok(!searchWithdrawn.items.some((i) => i.materialId === tempMaterialId), '撤回后 F1 不再命中')
  await expectError('撤回后学生读取资料 → 404 MATERIAL_NOT_FOUND', () => request('GET', `/api/v1/materials/${tempMaterialId}`, { token: studentToken }), 404, 'MATERIAL_NOT_FOUND')

  const restored = (await request('POST', `/api/v1/materials/${tempMaterialId}/restore`, {
    token: teacherToken, headers: { 'Idempotency-Key': key() },
  })).data
  ok(restored.material?.status === 'PUBLISHED', 'E13 恢复资料成功')
  const searchRestored = (await request('POST', `/api/v1/courses/${netCourse.id}/search`, {
    token: studentToken, body: { query: SMOKE_TOKEN, page: 1, pageSize: 10 },
  })).data
  ok(searchRestored.items.some((i) => i.materialId === tempMaterialId), '恢复后 F1 重新命中同一生效版本')
  const restoredSource = (await request('GET', `/api/v1/courses/${netCourse.id}/search/sources/${searchRestored.items.find((i) => i.materialId === tempMaterialId)?.chunkId}`, { token: studentToken })).data
  ok(restoredSource.content.includes(SMOKE_TOKEN), '恢复后 F2 可打开来源原文')

  await expectError('D4 非空知识库不可删除 → 409 KB_NOT_EMPTY', () => request('DELETE', `/api/v1/knowledge-bases/${tempKb.id}`, {
    token: teacherToken, headers: { 'Idempotency-Key': key(), 'X-Confirm-Resource': tempKb.id },
  }), 409, 'KB_NOT_EMPTY')

  // Delete material -> gone; KB delete
  await expectError('E14 缺少确认头 → 400 CONFIRMATION_REQUIRED', () => request('DELETE', `/api/v1/materials/${tempMaterialId}`, {
    token: teacherToken, headers: { 'Idempotency-Key': key() },
  }), 400, 'CONFIRMATION_REQUIRED')
  const delMaterial = await fetch(`${BASE}/api/v1/materials/${tempMaterialId}`, {
    method: 'DELETE', headers: { Authorization: `Bearer ${teacherToken}`, Origin: ORIGIN, 'Idempotency-Key': key(), 'X-Confirm-Resource': tempMaterialId },
  })
  ok(delMaterial.status === 204, 'E14 永久删除资料 → 204')
  const searchDeleted = (await request('POST', `/api/v1/courses/${netCourse.id}/search`, {
    token: studentToken, body: { query: SMOKE_TOKEN, page: 1, pageSize: 10 },
  })).data
  ok(!searchDeleted.items.some((i) => i.materialId === tempMaterialId), '删除后 F1 不再命中')
  await expectError('删除后读取资料 → 404 MATERIAL_NOT_FOUND', () => request('GET', `/api/v1/materials/${tempMaterialId}`, { token: teacherToken }), 404, 'MATERIAL_NOT_FOUND')
  await expectError('删除后来源原文 → 404 RESOURCE_NOT_FOUND', () => request('GET', `/api/v1/courses/${netCourse.id}/search/sources/${searchRestored.items.find((i) => i.materialId === tempMaterialId)?.chunkId}`, { token: studentToken }), 404, 'RESOURCE_NOT_FOUND')

  const delKb = await fetch(`${BASE}/api/v1/knowledge-bases/${tempKb.id}`, {
    method: 'DELETE', headers: { Authorization: `Bearer ${teacherToken}`, Origin: ORIGIN, 'Idempotency-Key': key(), 'X-Confirm-Resource': tempKb.id },
  })
  ok(delKb.status === 204, 'D4 删除已清空的临时知识库 → 204')
  await expectError('D4 再次删除 → 404 KB_NOT_FOUND', () => request('DELETE', `/api/v1/knowledge-bases/${tempKb.id}`, {
    token: teacherToken, headers: { 'Idempotency-Key': key(), 'X-Confirm-Resource': tempKb.id },
  }), 404, 'KB_NOT_FOUND')

  /* ------------------------------ 6. Admin ------------------------------ */
  section('6. 管理端审计、任务与健康摘要边界')
  const health = (await request('GET', '/api/v1/admin/system/health', { token: adminToken })).data
  ok(['UP', 'DEGRADED', 'DOWN'].includes(health.status), `B11 健康摘要 status=${health.status}`)
  ok(Array.isArray(health.components) && health.components.some((c) => c.name === 'database'), 'B11 返回组件状态')
  ok(health.queue && typeof health.queue.qaActive === 'number', 'B11 返回任务队列摘要')
  ok(!JSON.stringify(health).includes('password') && !JSON.stringify(health).includes('jdbc:'), 'B11 不泄露密钥/内部地址')

  const adminAudit = (await request('GET', '/api/v1/admin/audit-events?page=1&pageSize=50', { token: adminToken })).data
  ok(adminAudit.items.length > 0, `B9 平台审计有 ${adminAudit.total} 条事件`)
  ok(adminAudit.items.some((e) => e.action === 'VERSION_PUBLISHED' && e.courseId === netCourse.id), 'B9 可查到本次 VERSION_PUBLISHED 审计')
  const auditText = JSON.stringify(adminAudit.items)
  ok(!auditText.includes(SMOKE_TOKEN) && !auditText.includes('TCP 为什么需要三次握手'), 'B9 审计不包含资料正文或学生问题')
  await expectError('B9 时间倒置 → 422 AUDIT_QUERY_RANGE_INVALID', () => request('GET', `/api/v1/admin/audit-events?occurredFrom=${encodeURIComponent('2026-12-31T00:00:00Z')}&occurredTo=${encodeURIComponent('2026-12-01T00:00:00Z')}`, { token: adminToken }), 422, 'AUDIT_QUERY_RANGE_INVALID')

  const adminTasks = (await request('GET', `/api/v1/admin/tasks?page=1&pageSize=50&courseId=${netCourse.id}`, { token: adminToken })).data
  ok(adminTasks.items.length > 0, 'B10 平台任务列表按课程筛选有结果')
  ok(adminTasks.items.every((t) => !('materialTitle' in t) && !('materialId' in t) && !('versionNo' in t)), 'B10 管理员任务视图不含资料关联与标题')
  const adminTaskDetail = (await request('GET', `/api/v1/tasks/${adminTasks.items[0].id}`, { token: adminToken })).data
  ok(!('materialTitle' in adminTaskDetail) && !('materialId' in adminTaskDetail), 'E16 管理员任务详情无资料标题')
  await expectError('管理员读取教师任务详情以外的课程内容（资料）→ 403 FORBIDDEN', () => request('GET', `/api/v1/materials/${draftMaterial?.id || tempMaterialId}`, { token: adminToken }), 403, 'FORBIDDEN')

  const teacherAudit = (await request('GET', `/api/v1/courses/${netCourse.id}/audit-events?page=1&pageSize=50`, { token: teacherToken })).data
  ok(teacherAudit.items.length > 0 && teacherAudit.items.every((e) => e.audience === 'COURSE' && e.courseId === netCourse.id), 'E17 教师审计仅本课 COURSE 受众')
  ok(teacherAudit.items.some((e) => e.action === 'MATERIAL_UPLOADED'), 'E17 含本次资料上传审计')

  const users = (await request('GET', '/api/v1/admin/users?page=1&pageSize=50', { token: adminToken })).data
  ok(users.items.some((u) => u.username === 'student') && users.items.every((u) => !('passwordHash' in u)), 'B1 账号列表无密码字段')
  const adminDetail = (await request('GET', `/api/v1/admin/users/${users.items.find((u) => u.username === 'student').id}`, { token: adminToken })).data
  ok(Array.isArray(adminDetail.courseRelations) && adminDetail.courseRelations.length > 0, 'B3 账号详情含课程关系元数据')

  /* ------------------------------- Summary ------------------------------ */
  console.log(`\n════════════════════════════════════════`)
  console.log(`冒烟测试完成：通过 ${passed} 项，失败 ${failed} 项`)
  if (notes.length) {
    console.log('\n说明 / 跳过：')
    notes.forEach((n) => console.log(`  - ${n}`))
  }
  if (failed) {
    console.log('\n失败项：')
    failures.forEach((f) => console.log(`  ✗ ${f}`))
    process.exitCode = 1
  } else {
    console.log('✓ 所有断言通过')
  }
}

main().catch((err) => {
  console.error('\n冒烟测试异常终止：', err?.stack || err)
  process.exitCode = 1
})
