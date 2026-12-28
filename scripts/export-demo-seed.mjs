#!/usr/bin/env node
/**
 * 将已灌入演示数据的 H2 数据库导出为 Flyway 演示种子：
 *   backend/src/main/resources/db/demo/V3__demo_seed.sql
 *
 * 仅导出可公开的演示数据表（不导出会话/刷新令牌、幂等记录、embedding_space、flyway 历史）：
 *   app_user, audit_event, course, course_invite, course_member, knowledge_base, material,
 *   material_version, ingest_task, version_chunk, qa_session, qa_turn, qa_snapshot,
 *   qa_snapshot_version, qa_attempt, qa_attempt_event, qa_citation, qa_retrieval_record, purge_job
 *
 * 用法：
 *   node scripts/export-demo-seed.mjs                 # 自动用 H2 Script 导出 data/ 并生成 V3
 *   node scripts/export-demo-seed.mjs --data data-demo2
 *   node scripts/export-demo-seed.mjs --dump data-debug6/full.sql
 *   node scripts/export-demo-seed.mjs --out backend/src/main/resources/db/demo/V3__demo_seed.sql
 *
 * 生成 V3 前请先停止后端（H2 嵌入库同一时刻只允许一个进程写入）。`--dump` 可复用已有 H2 SCRIPT 文件。
 */
import fs from 'node:fs'
import path from 'node:path'
import os from 'node:os'
import { execFileSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const ROOT = path.resolve(__dirname, '..')
const args = process.argv.slice(2)
function arg(name, fallback = null) {
  const i = args.indexOf(`--${name}`)
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback
}

const dataDir = arg('data', 'data')
const dumpArg = arg('dump', null)
const outPath = path.resolve(ROOT, arg('out', 'backend/src/main/resources/db/demo/V3__demo_seed.sql'))

const INCLUDE = [
  'app_user',
  'audit_event',
  'course',
  'course_invite',
  'course_member',
  'knowledge_base',
  'material',
  'material_version',
  'ingest_task',
  'version_chunk',
  'qa_session',
  'qa_turn',
  'qa_snapshot',
  'qa_snapshot_version',
  'qa_attempt',
  'qa_attempt_event',
  'qa_citation',
  'qa_retrieval_record',
  'purge_job',
]
const EXCLUDE = ['flyway_schema_history', 'auth_session', 'auth_refresh_token', 'embedding_space', 'idempotency_record']

function findH2Jar() {
  if (process.env.H2_JAR && fs.existsSync(process.env.H2_JAR)) return process.env.H2_JAR
  const bases = [
    path.join(os.homedir(), '.m2', 'repository', 'com', 'h2database', 'h2'),
    path.join(ROOT, '.m2repo', 'com', 'h2database', 'h2'),
  ]
  const found = []
  for (const base of bases) {
    if (!fs.existsSync(base)) continue
    for (const ver of fs.readdirSync(base)) {
      const candidate = path.join(base, ver, `h2-${ver}.jar`)
      if (fs.existsSync(candidate)) found.push({ candidate, ver })
    }
  }
  found.sort((a, b) => b.ver.localeCompare(a.ver, undefined, { numeric: true }))
  if (found.length) return found[0].candidate
  throw new Error('未找到 H2 jar。请设置 H2_JAR 环境变量，或使用 --dump 传入已导出的 full.sql。')
}

function dumpDatabase() {
  const dir = path.resolve(ROOT, dataDir)
  const dbFile = path.join(dir, 'icla.mv.db')
  if (!fs.existsSync(dbFile)) throw new Error(`未找到 ${dbFile}。请先灌入演示数据，或用 --dump 指定已有 SCRIPT 文件。`)
  const h2 = findH2Jar()
  const dumpFile = path.join(dir, 'full.sql')
  const url = `jdbc:h2:file:${path.join(dir, 'icla')};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE`
  console.log(`H2 SCRIPT → ${path.relative(ROOT, dumpFile)}`)
  execFileSync('java', ['-cp', h2, 'org.h2.tools.Script', '-url', url, '-user', 'sa', '-script', dumpFile], { stdio: 'inherit' })
  return dumpFile
}

function extractBlocks(text) {
  const lines = text.replace(/\r\n/g, '\n').split('\n')
  const blocks = []
  const counts = {}
  let i = 0
  while (i < lines.length) {
    const m = lines[i].match(/^INSERT INTO "public"\."([a-z_]+)" VALUES\s*$/)
    if (!m) {
      i += 1
      continue
    }
    const table = m[1]
    const start = i
    i += 1
    while (i < lines.length && !/\);\s*$/.test(lines[i])) i += 1
    if (i >= lines.length) throw new Error(`未能定位 INSERT 结束行：${table}`)
    blocks.push({ table, sql: lines.slice(start, i + 1).join('\n').replace(/\s+$/, '') + '\n' })
    counts[table] = (counts[table] || 0) + 1
    i += 1
  }
  return { blocks, counts }
}

function main() {
  let dumpFile = dumpArg ? path.resolve(ROOT, dumpArg) : null
  if (!dumpFile) dumpFile = dumpDatabase()
  if (!fs.existsSync(dumpFile)) throw new Error(`找不到 dump：${dumpFile}`)
  console.log(`解析 ${path.relative(ROOT, dumpFile)} …`)
  const text = fs.readFileSync(dumpFile, 'utf8')
  const { blocks, counts } = extractBlocks(text)
  const unknown = Object.keys(counts).filter((t) => !INCLUDE.includes(t) && !EXCLUDE.includes(t))
  if (unknown.length) throw new Error(`发现未分类的表：${unknown.join(', ')}`)
  const selected = blocks.filter((b) => INCLUDE.includes(b.table))
  const totalRows = selected.reduce((sum, b) => sum + (b.sql.match(/^\(/gm) || []).length, 0)
  const header = [
    '-- ICLA · 演示数据快照（Flyway V3 / 仅 H2 本地演示模式加载）',
    '-- 由 scripts/export-demo-seed.mjs 从真实 API 驱动生成的 H2 数据库导出。',
    '-- 包含：5 个演示账号、7 门课程、32 份资料/版本/片段、7 个演示问答会话（五类结果类型）。',
    '-- 不包含：auth_session/auth_refresh_token、idempotency_record、embedding_space（V2 已写入）、flyway 历史。',
    '-- 本文件使用 H2 的 U&\'…\' 字符串语法，仅由默认（本地）Flyway 的 db/demo 位置执行；mysql profile 不加载。',
    `-- 导出表：${INCLUDE.join(', ')}`,
    '-- 数据行数（近似，按元组行计）：' + totalRows,
    '',
  ].join('\n')
  const out = header + selected.map((b) => `-- ${b.table}\n` + b.sql).join('\n')
  fs.mkdirSync(path.dirname(outPath), { recursive: true })
  fs.writeFileSync(outPath, out, 'utf8')
  console.log(`✓ 写入 ${path.relative(ROOT, outPath)}（${(out.length / 1024).toFixed(0)} KB）`)
  console.log('  各表 INSERT 组数：', selected.reduce((acc, b) => { acc[b.table] = (acc[b.table] || 0) + 1; return acc }, {}))
  if (totalRows < 100) console.warn('⚠ 数据量偏少，请确认种子是否完整。')
}

try {
  main()
} catch (err) {
  console.error('导出失败：', err.message)
  process.exitCode = 1
}
