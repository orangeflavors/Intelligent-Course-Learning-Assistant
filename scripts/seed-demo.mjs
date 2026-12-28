#!/usr/bin/env node
/**
 * ICLA 演示数据生成脚本（通过真实 HTTP API 驱动，可用于 H2 演示库或 MySQL 环境）。
 *
 * 用法（先启动后端，且数据库为空 / 仅含 bootstrap admin）：
 *   node scripts/seed-demo.mjs
 *   ICLA_BASE_URL=http://127.0.0.1:8090 node scripts/seed-demo.mjs
 * 重新灌种子会连续上传 32 份资料；请用 ICLA_UPLOAD_LIMIT_PER_HOUR=100 启动后端（正常演示默认 20/小时），
 * 否则第 21 份起会被 E2/E6 上传限流（429 RATE_LIMITED）拒绝。
 *
 * 生成内容：演示账号（admin、teacher、teacher2、student、student2）、6 门课程 + 人工智能导论、
 * 知识库、课程讲义（Markdown）、考核资料、1 份待发布草稿、课程邀请码、学生成员关系，
 * 以及 7 个覆盖五类结果类型的问答会话（若问答模块可用）。
 *
 * 首次运行后端时，Flyway 的 db/demo 迁移会直接载入由本脚本生成的快照，无需运行本脚本。
 * 本脚本用于重新生成演示数据、迁移到 MySQL，或验证完整 API 链路。
 */
import fs from 'node:fs'
import path from 'node:path'
import crypto from 'node:crypto'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const ROOT = path.resolve(__dirname, '..')
const BASE = (process.env.ICLA_BASE_URL || 'http://127.0.0.1:8090').replace(/\/$/, '')
const ORIGIN = new URL(BASE).origin
const DEMO_PASSWORD = process.env.ICLA_DEMO_PASSWORD || 'Study123!'
const ADMIN_PASSWORD = process.env.ICLA_ADMIN_PASSWORD || DEMO_PASSWORD
const META = JSON.parse(fs.readFileSync(path.join(ROOT, 'demo-data', 'meta.json'), 'utf8'))
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const key = () => `seed-${crypto.randomUUID()}`

class SeedError extends Error {
  constructor(message, status, code, details) {
    super(message)
    this.status = status
    this.code = code
    this.details = details
  }
}

async function api(method, urlPath, { token, body, headers = {}, form, expect } = {}) {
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
    res = await fetch(BASE + urlPath, { method, headers: h, body: payload, redirect: 'error' })
  } catch (err) {
    throw new SeedError(`无法连接 ${BASE}${urlPath}: ${err?.message || err}`, 0, 'NETWORK')
  }
  const text = await res.text()
  let data = null
  try {
    data = text ? JSON.parse(text) : null
  } catch {
    data = text
  }
  if (expect && res.status !== expect && !(Array.isArray(expect) && expect.includes(res.status))) {
    const e = data && typeof data === 'object' ? data : {}
    throw new SeedError(`${method} ${urlPath} -> ${res.status} ${e.code || ''} ${e.message || String(text).slice(0, 120)}`, res.status, e.code, e.details)
  }
  if (!res.ok) {
    const e = data && typeof data === 'object' ? data : {}
    const hint = res.status === 429 ? '（若为上传限流，请用 ICLA_UPLOAD_LIMIT_PER_HOUR=100 启动后端后重试）' : ''
    throw new SeedError(`${method} ${urlPath} -> ${res.status} ${e.code || ''} ${e.message || String(text).slice(0, 120)}${hint}`, res.status, e.code, e.details)
  }
  return { status: res.status, data, headers: res.headers }
}

async function login(username, password) {
  const { data } = await api('POST', '/api/v1/auth/login', { body: { username, password } })
  return data
}

async function changePassword(token, currentPassword, newPassword) {
  await api('PUT', '/api/v1/auth/password', { token, body: { currentPassword, newPassword }, expect: 204 })
}

async function ensureTeacher(adminToken, username, displayName) {
  const existing = await api('GET', `/api/v1/admin/users?keyword=${encodeURIComponent(username)}&page=1&pageSize=20`, { token: adminToken })
  const found = existing.data.items.find((u) => u.username === username)
  if (found) {
    const session = await login(username, DEMO_PASSWORD)
    return session.accessToken
  }
  const created = await api('POST', '/api/v1/admin/users', {
    token: adminToken,
    headers: { 'Idempotency-Key': key() },
    body: { username, displayName, role: 'TEACHER' },
    expect: 201,
  })
  const temp = created.data.temporaryPassword
  if (!temp || !created.data.user) throw new SeedError(`创建教师 ${username} 未返回临时密码`, 500, 'SEED')
  const first = await login(username, temp)
  await changePassword(first.accessToken, temp, DEMO_PASSWORD)
  const session = await login(username, DEMO_PASSWORD)
  return session.accessToken
}

async function ensureStudent(username, displayName) {
  try {
    await api('POST', '/api/v1/auth/register', { body: { username, displayName, password: DEMO_PASSWORD }, expect: [201, 409] })
  } catch (err) {
    if (err.status !== 409) throw err
  }
  const session = await login(username, DEMO_PASSWORD)
  return session.accessToken
}

async function courseList(token) {
  const { data } = await api('GET', '/api/v1/courses?page=1&pageSize=100', { token })
  return data.items
}

async function ensureCourse(token, name, description) {
  let list = await courseList(token)
  let course = list.find((c) => c.name === name)
  if (!course) {
    const { data } = await api('POST', '/api/v1/courses', {
      token,
      headers: { 'Idempotency-Key': key() },
      body: { name, description },
      expect: 201,
    })
    course = data
    console.log(`  创建课程：${name}`)
  }
  return course
}

async function ensureKb(token, courseId, name, description) {
  const { data } = await api('GET', `/api/v1/courses/${courseId}/knowledge-bases`, { token })
  let kb = data.items.find((k) => k.name === name)
  if (!kb) {
    kb = (await api('POST', `/api/v1/courses/${courseId}/knowledge-bases`, {
      token,
      headers: { 'Idempotency-Key': key() },
      body: { name, description },
      expect: 201,
    })).data
    console.log(`    创建知识库：${name}`)
  }
  return kb
}

async function ensureInvite(token, courseId) {
  const { data } = await api('POST', `/api/v1/courses/${courseId}/invite-code`, {
    token,
    headers: { 'Idempotency-Key': key() },
    expect: 201,
  })
  return data.code
}

async function redeem(token, code) {
  return api('POST', '/api/v1/course-invitations/redeem', {
    token,
    headers: { 'Idempotency-Key': key() },
    body: { code },
    expect: [200, 201],
  })
}

function mimeOf(filename) {
  if (filename.endsWith('.md')) return 'text/markdown'
  if (filename.endsWith('.txt')) return 'text/plain'
  if (filename.endsWith('.pdf')) return 'application/pdf'
  if (filename.endsWith('.docx')) return 'application/vnd.openxmlformats-officedocument.wordprocessingml.document'
  if (filename.endsWith('.pptx')) return 'application/vnd.openxmlformats-officedocument.presentationml.presentation'
  return 'application/octet-stream'
}

function findDemoFile(slug, filename) {
  const base = path.join(ROOT, 'demo-data', slug)
  const direct = path.join(base, filename)
  if (fs.existsSync(direct)) return direct
  const stack = [base]
  while (stack.length) {
    const dir = stack.pop()
    let entries = []
    try {
      entries = fs.readdirSync(dir, { withFileTypes: true })
    } catch {
      continue
    }
    for (const entry of entries) {
      const full = path.join(dir, entry.name)
      if (entry.isDirectory()) stack.push(full)
      else if (entry.name === filename) return full
    }
  }
  return direct
}

async function waitVersion(token, versionId, { timeoutMs = 60000 } = {}) {
  const deadline = Date.now() + timeoutMs
  let last = null
  while (Date.now() < deadline) {
    const { data } = await api('GET', `/api/v1/versions/${versionId}`, { token })
    last = data
    if (['PENDING_PUBLISH', 'FAILED', 'PUBLISHED', 'SUPERSEDED', 'CANCELLED'].includes(data.status)) return data
    await sleep(220)
  }
  throw new SeedError(`版本 ${versionId} 处理超时，最后状态 ${last?.status}`, 504, 'SEED_TIMEOUT')
}

async function ensureMaterial(token, courseId, kbId, kbName, doc, filePath) {
  // E1: teacher sees all non-deleted statuses. Reuse an existing material with same title + kb.
  const { data: page } = await api('GET', `/api/v1/courses/${courseId}/materials?kbId=${encodeURIComponent(kbId)}&keyword=${encodeURIComponent(doc.title)}&page=1&pageSize=100`, { token })
  const existing = page.items.find((m) => m.title === doc.title && m.kbId === kbId)
  let material = existing
  let version = null
  let taskId = null
  if (!existing) {
    const buf = fs.readFileSync(filePath)
    const form = new FormData()
    form.append('kbId', kbId)
    form.append('title', doc.title)
    form.append('allowDuplicateTitle', 'false')
    form.append('file', new Blob([buf], { type: mimeOf(filePath) }), path.basename(filePath))
    const res = await api('POST', `/api/v1/courses/${courseId}/materials`, {
      token,
      headers: { 'Idempotency-Key': key() },
      form,
      expect: 201,
    })
    material = res.data.material
    version = res.data.version
    taskId = res.data.task?.id
    console.log(`    上传：${doc.title} (${buf.length} B)`)
  } else if (existing.status === 'PUBLISHED') {
    console.log(`    已存在并发布：${doc.title}`)
    return { material: existing, version: null, published: true, skipped: true }
  } else if (existing.draftVersion?.id) {
    version = { id: existing.draftVersion.id, status: existing.draftVersion.status }
  }

  let vid = version?.id || existing?.draftVersion?.id
  if (!vid) {
    // E5 fallback: a material may exist without a draft (e.g. deleted last version).
    const { data } = await api('GET', `/api/v1/materials/${material.id}/versions`, { token })
    vid = data.items?.[0]?.id
  }
  if (!vid) throw new SeedError(`无法确定资料 ${doc.title} 的版本`, 500, 'SEED')
  let v = await waitVersion(token, vid)
  if (v.status === 'FAILED') {
    throw new SeedError(`资料「${doc.title}」入库失败：${v.failureCode || 'UNKNOWN'} ${v.failureStage || ''}`, 500, 'SEED_INGEST')
  }
  if (doc.draft) {
    console.log(`    保留待发布草稿：${doc.title} (v${v.versionNo || '?'} ${v.status})`)
    return { material, version: v, published: false, taskId }
  }
  if (v.status === 'PENDING_PUBLISH') {
    const prev = await api('GET', `/api/v1/versions/${vid}/preview?page=1&pageSize=20`, { token })
    const etag = prev.headers.get('etag')
    if (!etag) throw new SeedError(`预览 ${vid} 未返回 ETag`, 500, 'SEED')
    try {
      await api('POST', `/api/v1/versions/${vid}/publish`, {
        token,
        headers: { 'Idempotency-Key': key(), 'If-Match': etag },
        body: { acknowledgeWarnings: true },
        expect: 200,
      })
      console.log(`    发布：${doc.title} (v${v.versionNo})`)
    } catch (err) {
      if (err.status === 409 && err.code === 'STALE_PREVIEW') {
        const prev2 = await api('GET', `/api/v1/versions/${vid}/preview?page=1&pageSize=20`, { token })
        await api('POST', `/api/v1/versions/${vid}/publish`, {
          token,
          headers: { 'Idempotency-Key': key(), 'If-Match': prev2.headers.get('etag') },
          body: { acknowledgeWarnings: true },
          expect: 200,
        })
      } else throw err
    }
    v = (await api('GET', `/api/v1/versions/${vid}`, { token })).data
  }
  if (v.status !== 'PUBLISHED') throw new SeedError(`版本 ${vid} 发布后状态异常：${v.status}`, 500, 'SEED')
  return { material: { ...material, status: 'PUBLISHED' }, version: v, published: true, taskId }
}

async function waitAttempt(token, attemptId, timeoutMs = 60000) {
  const deadline = Date.now() + timeoutMs
  let last = null
  while (Date.now() < deadline) {
    const { data } = await api('GET', `/api/v1/qa/attempts/${attemptId}`, { token })
    last = data
    if (['COMPLETED', 'STOPPED', 'FAILED'].includes(data.status)) return data
    await sleep(220)
  }
  throw new SeedError(`回答尝试 ${attemptId} 等待超时：${last?.status}`, 504, 'SEED_QA_TIMEOUT')
}

async function seedQa(studentToken, scenarios, kbMap, courseMap) {
  const results = []
  for (const sc of scenarios) {
    const courseId = courseMap[sc.course]
    if (!courseId) {
      console.warn(`  跳过问答（找不到课程 ${sc.course}）`)
      continue
    }
    const kbs = kbMap[sc.course] || []
    if (!kbs.length) {
      console.warn(`  跳过问答（课程 ${sc.course} 无知识库）`)
      continue
    }
    try {
      const session = (await api('POST', `/api/v1/courses/${courseId}/qa/sessions`, {
        token: studentToken,
        headers: { 'Idempotency-Key': key() },
        body: { knowledgeBaseIds: kbs.map((k) => k.id) },
        expect: 201,
      })).data
      const accepted = (await api('POST', `/api/v1/qa/sessions/${session.id}/turns`, {
        token: studentToken,
        headers: { 'Idempotency-Key': key() },
        body: { question: sc.question },
        expect: 202,
      })).data
      const detail = await waitAttempt(studentToken, accepted.attemptId)
      const item = {
        label: sc.label,
        course: sc.course,
        courseId,
        sessionId: session.id,
        turnId: accepted.turnId,
        attemptId: accepted.attemptId,
        question: sc.question,
        status: detail.status,
        resultType: detail.resultType || null,
        visibility: detail.visibility,
        citations: detail.answer?.citations?.map((c) => ({ refNo: c.refNo, title: c.title, versionNo: c.versionNo, locatorLabel: c.locatorLabel, versionRelation: c.versionRelation })) || [],
        expected: sc.expected,
      }
      results.push(item)
      console.log(`  问答：${sc.question} → ${detail.status} / ${detail.resultType || detail.stopReason || detail.failure?.code || '-'}${sc.expected ? `（预期 ${sc.expected}）` : ''}`)
    } catch (err) {
      console.warn(`  ⚠ 问答种子失败：${sc.question} — ${err.message}`)
      results.push({ label: sc.label, course: sc.course, question: sc.question, error: err.message })
    }
  }
  return results
}

async function main() {
  console.log(`ICLA 演示数据种子 → ${BASE}`)
  const admin = await login('admin', ADMIN_PASSWORD)
  const adminToken = admin.accessToken
  const teacherToken = await ensureTeacher(adminToken, 'teacher', '陈知远')
  const teacher2Token = await ensureTeacher(adminToken, 'teacher2', '李思齐')
  const studentToken = await ensureStudent('student', '林同学')
  const student2Token = await ensureStudent('student2', '周同学')
  console.log('✓ 演示账号：admin / teacher / teacher2 / student / student2')

  const teacherTokens = { teacher: teacherToken, teacher2: teacher2Token }
  const courseMap = {}
  const kbMap = {}
  const inviteCodes = {}
  const materialSummary = []
  const failures = []

  // 1) 创建课程、知识库、资料、邀请码、成员关系
  for (const course of META.courses) {
    const token = teacherTokens[course.teacher] || teacherToken
    console.log(`\n▶ 课程：${course.name}`)
    const created = await ensureCourse(token, course.name, course.description)
    courseMap[course.name] = created.id
    kbMap[course.name] = []
    for (const kb of course.knowledgeBases) {
      const kbRow = await ensureKb(token, created.id, kb.name, kb.description || '')
      kbMap[course.name].push({ id: kbRow.id, name: kb.name })
      for (const doc of kb.docs) {
        const filePath = findDemoFile(course.slug, doc.file)
        if (!fs.existsSync(filePath)) {
          console.warn(`  ⚠ 缺少资料文件：${filePath}`)
          failures.push({ course: course.name, title: doc.title, error: 'file missing' })
          continue
        }
        try {
          const res = await ensureMaterial(token, created.id, kbRow.id, kb.name, doc, filePath)
          materialSummary.push({ course: course.name, title: doc.title, kb: kb.name, draft: !!doc.draft, materialId: res.material?.id, versionId: res.version?.id || null, published: res.published })
        } catch (err) {
          console.warn(`  ⚠ 资料「${doc.title}」失败：${err.message}`)
          failures.push({ course: course.name, title: doc.title, error: err.message })
        }
      }
    }
    // 邀请码：每课生成一次当前有效码，学生兑换加入；AI 课留作 C7 演示，不让 student 加入
    const code = await ensureInvite(token, created.id)
    inviteCodes[course.name] = code
    const members = course.members || []
    if (members.includes('student')) await redeem(studentToken, code)
    if (members.includes('student2')) await redeem(student2Token, code)
    console.log(`  邀请码：${code} · 学生成员：${members.join(', ') || '无（用于演示邀请码加入）'}`)
  }

  // 2) 演示问答会话（五类结果 + 计算 + 普通有据）
  let qaSessions = []
  if (process.env.ICLA_SEED_SKIP_QA !== '1') {
    console.log('\n▶ 生成演示问答会话')
    const scenarios = [
      { label: '网络-有据回答', course: '计算机网络', question: 'TCP 为什么需要三次握手？', expected: 'GROUNDED' },
      { label: '数据库-计算题', course: '数据库原理', question: '实验 85 分、作业 90 分、期末 88 分，总评是多少？', expected: 'GROUNDED' },
      { label: '数据库-需澄清', course: '数据库原理', question: '我的总评是多少？', expected: 'NEEDS_CLARIFICATION' },
      { label: '软工-来源冲突', course: '软件工程', question: '软件工程课程的总评成绩怎么计算？', expected: 'CONFLICTING_SOURCES' },
      { label: '数据库-部分有据', course: '数据库原理', question: '事务的 ACID 特性和 CAP 定理分别是什么？', expected: 'PARTIALLY_GROUNDED' },
      { label: '网络-证据不足', course: '计算机网络', question: '火星上有什么水果？', expected: 'INSUFFICIENT_EVIDENCE' },
      { label: '数据结构-有据回答', course: '数据结构', question: '快速排序的时间复杂度是多少？', expected: 'GROUNDED' },
    ]
    qaSessions = await seedQa(studentToken, scenarios, kbMap, courseMap)
  }

  const result = {
    generatedAt: new Date().toISOString(),
    baseUrl: BASE,
    accounts: {
      admin: { username: 'admin', password: ADMIN_PASSWORD },
      teacher: { username: 'teacher', password: DEMO_PASSWORD },
      teacher2: { username: 'teacher2', password: DEMO_PASSWORD },
      student: { username: 'student', password: DEMO_PASSWORD },
      student2: { username: 'student2', password: DEMO_PASSWORD },
    },
    courses: Object.entries(courseMap).map(([name, id]) => ({ name, id, knowledgeBases: kbMap[name] || [] })),
    inviteCodes,
    aiInviteCode: inviteCodes['人工智能导论'] || null,
    materials: materialSummary,
    qaSessions,
    failures,
  }
  fs.writeFileSync(path.join(ROOT, 'demo-data', 'seed-result.json'), JSON.stringify(result, null, 2), 'utf8')
  console.log('\n✓ 演示数据种子完成')
  console.log(`  人工智能导论邀请码：${result.aiInviteCode || '（未生成）'}`)
  console.log(`  资料成功：${materialSummary.length}，失败：${failures.length}；问答：${qaSessions.length}`)
  if (failures.length) {
    console.log('  失败项：')
    failures.forEach((f) => console.log(`   - ${f.course} / ${f.title}: ${f.error}`))
  }
  const qaBad = qaSessions.filter((s) => s.error || (s.expected && s.resultType !== s.expected))
  if (qaBad.length) {
    console.log('  需要关注的问答：')
    qaBad.forEach((s) => console.log(`   - ${s.question}: got ${s.error || s.resultType}, expected ${s.expected}`))
  }
}

main().catch((err) => {
  console.error('\n种子脚本失败：', err.message)
  if (err.details) console.error('details:', JSON.stringify(err.details))
  process.exitCode = 1
})
