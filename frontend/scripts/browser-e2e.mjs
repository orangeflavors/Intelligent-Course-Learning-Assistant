#!/usr/bin/env node
/**
 * ICLA 浏览器端到端走查（Playwright Core + 本机 Microsoft Edge，无需下载浏览器）。
 *
 * 前置：最终 JAR 已启动（含演示数据，默认 http://127.0.0.1:8090）：
 *   ICLA_BASE_URL=http://127.0.0.1:8090 node frontend/scripts/browser-e2e.mjs
 *
 * 输出：docs/screenshots/*.png，以及控制台验收结果。脚本会修改演示库中的《图算法补充讲义》
 * 草稿状态（走查“预览→确认发布”），因此请用于临时/演示实例，不要用于正式库。
 */
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright-core'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const FRONTEND = path.resolve(__dirname, '..')
const ROOT = path.resolve(FRONTEND, '..')
const SHOTS = path.join(ROOT, 'docs', 'screenshots')
const BASE = (process.env.ICLA_BASE_URL || 'http://127.0.0.1:8090').replace(/\/$/, '')
const EDGE = process.env.EDGE_PATH || 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe'

fs.mkdirSync(SHOTS, { recursive: true })

let passed = 0
let failed = 0
const failures = []
const consoleErrors = []
let currentPage = null

function ok(condition, label, extra = '') {
  if (condition) {
    passed += 1
    console.log(`  ✓ ${label}${extra ? ` — ${extra}` : ''}`)
  } else {
    failed += 1
    failures.push(label)
    console.log(`  ✗ ${label}${extra ? ` — ${extra}` : ''}`)
  }
  return condition
}
function section(t) {
  console.log(`\n▶ ${t}`)
}
async function shot(page, name) {
  const file = path.join(SHOTS, name)
  await page.screenshot({ path: file, animations: 'disabled' })
  console.log(`  📸 docs/screenshots/${name}`)
}
function attach(page, tag) {
  page.on('pageerror', (err) => {
    consoleErrors.push(`[${tag}] pageerror: ${err.message}`)
  })
  page.on('console', (msg) => {
    if (msg.type() === 'error') {
      const text = msg.text()
      if (!/Failed to load resource.*favicon|net::ERR_ABORTED/.test(text)) consoleErrors.push(`[${tag}] console: ${text}`)
    }
  })
}

async function loginAs(page, roleLabel) {
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('.demo-account', { timeout: 15000 })
  await page.locator('.demo-account', { hasText: roleLabel }).first().click()
  await page.waitForURL(/\/courses|\/admin\/users/, { timeout: 20000 })
  await page.waitForTimeout(500)
}

async function main() {
  if (!fs.existsSync(EDGE)) throw new Error(`未找到 Edge：${EDGE}。可设置 EDGE_PATH。`)
  console.log(`ICLA 浏览器走查 · ${BASE}`)
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, args: ['--disable-gpu', '--hide-scrollbars'] })

  try {
    /* ---------------------------- Student journey --------------------------- */
    section('1. 学生：登录 → 我的课程 → 课程空间')
    const studentCtx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN', timezoneId: 'Asia/Shanghai' })
    const page = await studentCtx.newPage()
    currentPage = page
    attach(page, 'student')
    await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
    await page.waitForSelector('.auth-page')
    await page.waitForTimeout(400)
    ok((await page.locator('h2').first().innerText()).includes('登录学习空间'), '登录页展示登录表单')
    ok((await page.locator('.demo-account').count()) === 3, '登录页提供 3 个演示账号一键入口')
    await shot(page, '01-login.png')

    await page.locator('.demo-account', { hasText: '学生' }).first().click()
    await page.waitForURL('**/courses', { timeout: 20000 })
    await page.waitForSelector('.course-card', { timeout: 15000 })
    await page.waitForTimeout(600)
    ok((await page.locator('.course-card').count()) === 6, '学生可见 6 门已加入课程', `${await page.locator('.course-card').count()} 门`)
    ok(await page.getByText('计算机网络', { exact: false }).first().isVisible(), '课程卡片展示计算机网络')
    await shot(page, '02-courses.png')

    await page.locator('.course-card', { hasText: '计算机网络' }).first().click()
    await page.waitForURL(/\/courses\/[0-9a-f-]+$/, { timeout: 15000 })
    await page.waitForSelector('.home-hero', { timeout: 15000 })
    await page.waitForTimeout(700)
    ok((await page.locator('.material-card').count()) >= 5, '课程空间展示已发布资料目录', `${await page.locator('.material-card').count()} 份`)
    ok(await page.getByText('已发布资料', { exact: false }).first().isVisible(), '学生看到已发布资料标签')
    await shot(page, '03-course-home.png')

    /* ------------------------------ Search flow ----------------------------- */
    section('2. 学生：知识检索 → 高亮 → 来源原文 → 返回重校验')
    await page.locator('a[href$="/search"]').first().click()
    await page.waitForURL(/\/courses\/[0-9a-f-]+\/search/, { timeout: 15000 })
    const searchInput = page.locator('.search-input-wrap input')
    await searchInput.waitFor({ timeout: 15000 })
    await searchInput.fill('TCP 为什么需要三次握手？')
    await searchInput.press('Enter')
    await page.waitForSelector('.result-card', { timeout: 20000 })
    await page.waitForTimeout(700)
    ok((await page.locator('.result-card').count()) >= 1, '检索展示结果卡片', `${await page.locator('.result-card').count()} 条`)
    ok((await page.locator('.result-card mark.hit').count()) >= 1, '结果片段包含命中高亮')
    ok(await page.getByText('TCP 三次握手', { exact: false }).first().isVisible(), '片段展示三次握手原文')
    await shot(page, '04-search.png')

    await page.locator('.result-card').first().getByRole('button', { name: /查看原文/ }).click()
    await page.waitForSelector('.source-drawer', { timeout: 10000 })
    await page.waitForSelector('.source-content', { timeout: 10000 })
    await page.waitForTimeout(400)
    ok((await page.locator('.source-content').innerText()).includes('三次握手'), '来源抽屉展示原文')
    ok((await page.locator('.source-drawer').innerText()).includes('文本定位视图'), '来源抽屉标明文本定位视图')
    await shot(page, '05-source-drawer.png')
    await page.locator('.source-drawer .drawer-close').click()
    await page.waitForSelector('.source-drawer', { state: 'detached', timeout: 10000 })
    await page.waitForSelector('.result-card', { timeout: 15000 })
    await page.waitForTimeout(500)
    ok((await page.locator('.result-card').count()) >= 1, '关闭来源后重新校验并保留检索结果')
    await studentCtx.close()

    /* ----------------------------- Student QA flow -------------------------- */
    section('3. 学生：问答首页 → 预置会话 → 引用原文 → 追问流式')
    const qaCtx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN', timezoneId: 'Asia/Shanghai' })
    const qaPage = await qaCtx.newPage()
    currentPage = qaPage
    attach(qaPage, 'student')
    await loginAs(qaPage, '学生')
    await qaPage.locator('.course-card', { hasText: '计算机网络' }).first().click()
    await qaPage.waitForSelector('.home-hero')
    await qaPage.locator('a[href$="/qa"]').first().click()
    await qaPage.waitForURL(/\/courses\/[0-9a-f-]+\/qa$/, { timeout: 15000 })
    await qaPage.waitForSelector('.session-row', { timeout: 15000 })
    await qaPage.waitForTimeout(700)
    ok((await qaPage.locator('.session-row').count()) >= 2, '问答首页展示历史会话（含预置会话）', `${await qaPage.locator('.session-row').count()} 个`)
    ok((await qaPage.locator('.kb-list, [aria-label="选择新会话的知识库范围"]').count()) >= 1, '问答首页提供知识库范围选择')
    await shot(qaPage, '06-qa-home.png')

    await qaPage.locator('.session-row', { hasText: 'TCP 为什么需要三次握手' }).first().locator('.session-main').click()
    await qaPage.waitForURL(/\/courses\/[0-9a-f-]+\/qa\/[0-9a-f-]+$/, { timeout: 15000 })
    await qaPage.waitForSelector('.answer-card', { timeout: 20000 })
    await qaPage.waitForFunction(() => document.querySelectorAll('.answer-card[aria-busy="true"]').length === 0, null, { timeout: 30000 }).catch(() => {})
    await qaPage.waitForTimeout(900)
    ok((await qaPage.locator('.turn-question').count()) >= 1, '回放展示用户问题气泡')
    const firstAnswerText = await qaPage.locator('.answer-card').first().innerText()
    ok(firstAnswerText.includes('有据回答'), '回答卡展示“有据回答”结果类型')
    ok(firstAnswerText.includes('AI 依据课程资料生成'), '回答包含 AI 据资料生成声明')
    ok((await qaPage.locator('.citation-ref').count()) >= 1, '正文引用编号可点击')
    await shot(qaPage, '07-qa-session.png')

    await qaPage.locator('.citation-ref').first().click()
    await qaPage.waitForSelector('.cite-drawer', { timeout: 10000 })
    await qaPage.waitForTimeout(700)
    const dialogText = await qaPage.locator('.cite-drawer').innerText()
    ok(dialogText.includes('引用') || dialogText.includes('原文'), '引用抽屉展示引文/原文')
    ok(dialogText.includes('文本定位视图') || dialogText.includes('版本'), '引用抽屉展示版本与定位信息')
    await shot(qaPage, '08-citation-drawer.png')
    await qaPage.keyboard.press('Escape')
    await qaPage.waitForSelector('.cite-drawer', { state: 'detached', timeout: 6000 }).catch(() => {})
    await qaPage.waitForTimeout(500)

    const beforeTurns = await qaPage.locator('.turn-question').count()
    const composer = qaPage.locator('.composer-input')
    await composer.fill('TCP 和 UDP 有什么区别？')
    await qaPage.locator('.send-btn').click()
    await qaPage.waitForFunction((n) => document.querySelectorAll('.turn-question').length > n, beforeTurns, { timeout: 12000 })
    // Try to catch the in-flight streaming state for a screenshot.
    try {
      await qaPage.waitForSelector('.answer-card.active', { timeout: 2500 })
      await shot(qaPage, '09-qa-streaming.png')
    } catch {
      console.log('  · 生成速度较快，未捕获到中间流式帧（不影响终态验证）')
    }
    await qaPage.waitForFunction(() => {
      const cards = [...document.querySelectorAll('.answer-card')]
      return cards.length >= 2 && cards.every((c) => c.getAttribute('aria-busy') !== 'true') && !document.querySelector('.answer-card.active')
    }, null, { timeout: 45000 })
    await qaPage.waitForTimeout(700)
    ok((await qaPage.locator('.turn-question').count()) > beforeTurns, '追问提交后新增轮次')
    ok((await qaPage.locator('.answer-card').last().innerText()).includes('AI 依据课程资料生成'), '追问终态展示已核验回答')
    await shot(qaPage, '10-qa-followup.png')
    await qaCtx.close()

    /* ----------------------------- Teacher flow ----------------------------- */
    section('4. 教师：教学管理 → 预览 → 确认发布 → 任务与审计')
    const teacherCtx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN', timezoneId: 'Asia/Shanghai' })
    const tPage = await teacherCtx.newPage()
    currentPage = tPage
    attach(tPage, 'teacher')
    await loginAs(tPage, '教师')
    await tPage.waitForSelector('.course-card')
    await tPage.waitForTimeout(500)
    await tPage.locator('.course-card', { hasText: '数据结构' }).first().getByRole('button', { name: /教学管理/ }).click()
    await tPage.waitForURL(/\/teacher\/courses\/[0-9a-f-]+\/materials/, { timeout: 15000 })
    await tPage.waitForSelector('.material-card', { timeout: 15000 })
    await tPage.waitForTimeout(900)
    const materialsText = await tPage.locator('.page-shell').innerText()
    ok(materialsText.includes('教学管理'), '教学管理页加载')
    ok((await tPage.locator('.material-card').count()) >= 5, '教师可见全部资料（含草稿）', `${await tPage.locator('.material-card').count()} 份`)
    ok((await tPage.locator('.material-card', { hasText: '图算法补充讲义' }).count()) === 1, '展示待发布草稿《图算法补充讲义》')
    await shot(tPage, '11-teacher-workspace.png')

    const draftCard = tPage.locator('.material-card', { hasText: '图算法补充讲义' }).first()
    await draftCard.getByRole('button', { name: /^预览$/ }).click()
    await tPage.waitForURL(/\/teacher\/versions\/[0-9a-f-]+\/preview/, { timeout: 15000 })
    await tPage.waitForSelector('.chunk-card, .chunk-item, .chunk', { timeout: 15000 }).catch(() => {})
    await tPage.waitForTimeout(1000)
    const previewText = await tPage.locator('.page-shell').innerText()
    ok(previewText.includes('预览与发布'), '版本预览页加载')
    ok(previewText.includes('图算法补充讲义'), '预览页展示资料标题')
    ok(previewText.includes('Dijkstra') || previewText.includes('最短路径'), '预览页展示解析后的片段原文')
    await shot(tPage, '12-teacher-preview.png')

    const publishButtons = tPage.getByRole('button', { name: /确认发布/ })
    const publishCount = await publishButtons.count()
    ok(publishCount >= 1, '存在“确认发布”操作入口')
    if (publishCount >= 1) {
      await publishButtons.first().click()
      await tPage.waitForSelector('.el-message-box', { timeout: 8000 })
      await shot(tPage, '13-publish-confirm.png')
      await tPage.locator('.el-message-box__btns .el-button--primary').click()
      await tPage.waitForURL(/\/teacher\/courses\/[0-9a-f-]+\/materials/, { timeout: 20000 })
      await tPage.waitForSelector('.material-card', { timeout: 15000 })
      await tPage.waitForTimeout(1200)
      ok(true, '确认发布后返回资料工作台')
      await shot(tPage, '14-teacher-after-publish.png')
    }
    const teacherCourseId = tPage.url().match(/\/courses\/([0-9a-f-]+)\//)?.[1]
    if (teacherCourseId) {
      await tPage.goto(`${BASE}/teacher/courses/${teacherCourseId}/tasks`, { waitUntil: 'domcontentloaded' })
      await tPage.waitForTimeout(1500)
      await shot(tPage, '15-teacher-tasks.png')
      await tPage.goto(`${BASE}/teacher/courses/${teacherCourseId}/audit`, { waitUntil: 'domcontentloaded' })
      await tPage.waitForTimeout(1500)
      await shot(tPage, '16-teacher-audit.png')
    }
    await teacherCtx.close()

    /* ------------------------------ Admin flow ------------------------------ */
    section('5. 管理员：账号/课程/任务/审计/运行状态')
    const adminCtx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN', timezoneId: 'Asia/Shanghai' })
    const aPage = await adminCtx.newPage()
    currentPage = aPage
    attach(aPage, 'admin')
    await loginAs(aPage, '管理员')
    await aPage.waitForURL(/\/admin\/users/, { timeout: 15000 })
    await aPage.waitForSelector('.data-table tbody tr', { timeout: 15000 })
    await aPage.waitForTimeout(700)
    ok((await aPage.locator('.data-table tbody tr').count()) >= 5, '账号管理表格加载')
    ok((await aPage.locator('.page-shell').innerText()).includes('仅元数据'), '管理端标明元数据边界')
    await shot(aPage, '17-admin-users.png')

    await aPage.goto(`${BASE}/admin/courses`, { waitUntil: 'domcontentloaded' })
    await aPage.waitForSelector('.data-table tbody tr', { timeout: 15000 })
    await aPage.waitForTimeout(700)
    ok((await aPage.locator('.page-shell').innerText()).includes('课程治理'), '课程治理页加载')
    await shot(aPage, '18-admin-courses.png')

    await aPage.goto(`${BASE}/admin/tasks`, { waitUntil: 'domcontentloaded' })
    await aPage.waitForTimeout(1200)
    await shot(aPage, '19-admin-tasks.png')

    await aPage.goto(`${BASE}/admin/audit`, { waitUntil: 'domcontentloaded' })
    await aPage.waitForSelector('.data-table tbody tr', { timeout: 15000 })
    await aPage.waitForTimeout(700)
    ok((await aPage.locator('.page-shell').innerText()).includes('只读'), '审计日志页加载')
    await shot(aPage, '20-admin-audit.png')

    await aPage.goto(`${BASE}/admin/system`, { waitUntil: 'domcontentloaded' })
    await aPage.waitForSelector('.health-hero', { timeout: 15000 })
    await aPage.waitForTimeout(900)
    const healthText = await aPage.locator('.page-shell').innerText()
    ok(healthText.includes('运行正常') || healthText.includes('部分降级'), '运行状态页加载健康摘要')
    ok(healthText.includes('组件状态') && healthText.includes('任务队列'), '运行状态页展示组件与队列')
    await shot(aPage, '21-admin-system.png')
    await adminCtx.close()

    /* ------------------------------- Mobile login --------------------------- */
    section('6. 窄屏冒烟（基础响应式）')
    const mCtx = await browser.newContext({ viewport: { width: 390, height: 844 }, locale: 'zh-CN', timezoneId: 'Asia/Shanghai' })
    const mPage = await mCtx.newPage()
    currentPage = mPage
    attach(mPage, 'mobile')
    await mPage.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
    await mPage.waitForSelector('.auth-page')
    await mPage.waitForTimeout(500)
    ok(await mPage.locator('.demo-account').first().isVisible(), '窄屏登录页可用')
    await shot(mPage, '22-mobile-login.png')
    await mCtx.close()
  } finally {
    await browser.close().catch(() => {})
  }

  console.log(`\n════════════════════════════════════════`)
  console.log(`浏览器走查完成：通过 ${passed} 项，失败 ${failed} 项；截图 ${fs.readdirSync(SHOTS).filter((f) => f.endsWith('.png')).length} 张`)
  if (consoleErrors.length) {
    console.log('\n⚠ 控制台/页面错误：')
    ;[...new Set(consoleErrors)].slice(0, 20).forEach((e) => console.log(`  - ${e}`))
  }
  if (failed) {
    console.log('\n失败项：')
    failures.forEach((f) => console.log(`  ✗ ${f}`))
    process.exitCode = 1
  } else {
    console.log('✓ 浏览器主链路全部通过')
  }
}

main().catch((err) => {
  console.error('\n浏览器走查异常终止：', err?.message || err)
  if (currentPage) {
    try {
      console.error('当前 URL:', currentPage.url())
    } catch {}
  }
  process.exitCode = 1
})
