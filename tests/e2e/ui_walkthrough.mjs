#!/usr/bin/env node
// AItoubiao 前端页面走查：登录页、全部一级/二级页面与关键详情页截图、控制台/页面错误收集。
import fs from 'node:fs';
import path from 'node:path';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const require = createRequire(import.meta.url);
const BASE = process.env.E2E_BASE || 'http://127.0.0.1:8610';
const TOKEN = process.env.E2E_TOKEN || '';
const OUT_DIR = path.join(__dirname, 'artifacts', 'ui');
const REPORT = path.join(__dirname, 'artifacts', 'ui_report.json');

const candidates = [
  process.env.E2E_PW_MODULES,
  '/tmp/pw/node_modules/playwright-core',
  'playwright-core',
].filter(Boolean);
let chromium = null;
for (const c of candidates) {
  try { ({ chromium } = require(c)); break; } catch (e) { /* next */ }
}
if (!chromium) {
  console.error('playwright-core not found; set E2E_PW_MODULES');
  process.exit(2);
}
const chromeCandidates = [
  process.env.E2E_CHROMIUM,
  '/home/jakubik/.cache/ms-playwright/chromium-1208/chrome-linux/chrome',
  '/usr/bin/google-chrome',
  '/usr/bin/chromium',
  '/usr/bin/chromium-browser',
].filter(Boolean);
const executablePath = chromeCandidates.find((p) => fs.existsSync(p));
if (!executablePath) {
  console.error('chromium not found; set E2E_CHROMIUM');
  process.exit(2);
}
fs.mkdirSync(OUT_DIR, { recursive: true });

const report = {
  base: BASE,
  started_at: new Date().toISOString(),
  screenshot_dir: OUT_DIR,
  pages_checked: 0,
  pages: [],
  console_errors: [],
  page_errors: [],
  http_errors: [],
  overflow: [],
  layout: {},
};

function safeName(route) {
  return route.replace(/^\//, '').replace(/[/?=&]+/g, '_') || 'root';
}

async function main() {
  const browser = await chromium.launch({ executablePath, args: ['--no-sandbox', '--disable-dev-shm-usage'] });

  // 1) 登录页（未登录上下文）
  {
    const ctx = await browser.newContext({ viewport: { width: 1440, height: 950 }, locale: 'zh-CN' });
    const page = await ctx.newPage();
    const errs = [];
    page.on('console', (m) => { if (m.type() === 'error' && !m.text().includes('401')) errs.push('LOGIN CONSOLE: ' + m.text()); });
    page.on('pageerror', (e) => errs.push('LOGIN PAGEERR: ' + e.message));
    const resp = await page.goto(BASE + '/login', { waitUntil: 'networkidle', timeout: 30000 });
    await page.waitForTimeout(600);
    await page.screenshot({ path: path.join(OUT_DIR, 'login.png'), fullPage: false });
    const hasUser = await page.locator('input[type="text"], input[autocomplete="username"]').count();
    const hasPwd = await page.locator('input[type="password"]').count();
    const hasCaptchaImg = await page.locator('img[src^="data:image/png"], img[alt*="验证码"]').count();
    const bodyText = await page.locator('body').innerText();
    report.layout.login = {
      status: resp ? resp.status() : 0,
      hasUsername: hasUser > 0,
      hasPassword: hasPwd > 0,
      hasCaptchaImage: hasCaptchaImg > 0,
      hasPasswordHint: bodyText.includes('初始管理员密码'),
    };
    report.pages.push({ route: '/login', title: await page.title(), status: resp ? resp.status() : 0, screenshot: 'login.png', text: bodyText.slice(0, 120) });
    report.pages_checked += 1;
    for (const e of errs) report.console_errors.push(e);
    await ctx.close();
  }

  if (!TOKEN) {
    report.notes = '未提供 E2E_TOKEN，仅检查登录页。';
    fs.writeFileSync(REPORT, JSON.stringify(report, null, 2));
    await browser.close();
    return;
  }

  // 2) 已登录上下文
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 950 }, locale: 'zh-CN' });
  await ctx.addCookies([{ name: 'bid_session', value: TOKEN, url: BASE }]);

  const apiGet = async (p) => {
    try {
      const r = await ctx.request.get(BASE + p, { timeout: 15000 });
      if (!r.ok()) return null;
      return await r.json();
    } catch (e) { return null; }
  };
  const companies = (await apiGet('/api/companies')) || [];
  const company = companies.find((c) => String(c.name || '').includes('演智测试')) || companies[0];
  const cid = company ? company.id : 0;
  const libs = cid ? ((await apiGet('/api/library?company_id=' + cid)) || []) : [];
  const subs = (await apiGet('/api/subscriptions')) || [];
  const accounts = (await apiGet('/api/platform_accounts')) || [];
  const srcData = (await apiGet('/api/sources')) || {};
  const sources = srcData.sources || [];
  const projectsData = (await apiGet('/api/projects')) || {};
  const projects = projectsData.items || [];
  const noticesData = (await apiGet('/api/notices?only_matched=0&size=20')) || {};
  const notices = noticesData.items || [];
  const mainProject = projects.find((p) => String(p.name || '').includes('演智测试')) || projects[0];
  const pid = mainProject ? mainProject.id : 0;
  const mainNotice = notices.find((n) => String(n.title || '').includes('演智测试')) || notices[0];
  const nid = mainNotice ? mainNotice.id : 0;
  const did = mainProject && mainProject.doc_id ? mainProject.doc_id : 0;

  const routes = [];
  const add = (r) => { if (r && !routes.some((x) => x.route === r.route)) routes.push(r); };
  add({ route: '/dashboard', name: '工作台' });
  add({ route: '/notices', name: '标讯中心' });
  if (nid) add({ route: '/notices/' + nid, name: '标讯详情' });
  add({ route: '/projects', name: '投标项目' });
  add({ route: '/projects/new', name: '新建项目' });
  if (pid) {
    add({ route: '/projects/' + pid, name: '项目详情' });
    add({ route: '/projects/' + pid + '/edit', name: '编辑项目' });
    add({ route: '/projects/' + pid + '/tender', name: '招标文件' });
    add({ route: '/projects/' + pid + '/checklist', name: '投标清单' });
    add({ route: '/projects/' + pid + '/bid', name: '标书编辑' });
    add({ route: '/projects/' + pid + '/check', name: '合规体检' });
    add({ route: '/projects/' + pid + '/submit', name: '投递与结果' });
  }
  add({ route: '/library' + (cid ? '?company_id=' + cid : ''), name: '资料库' });
  add({ route: '/library/new', name: '新建资料' });
  if (libs.length) {
    add({ route: '/library/' + libs[0].id, name: '资料详情' });
    add({ route: '/library/' + libs[0].id + '/edit', name: '编辑资料' });
  }
  add({ route: '/companies', name: '企业主体' });
  add({ route: '/companies/new', name: '新建主体' });
  if (cid) {
    add({ route: '/companies/' + cid, name: '主体详情' });
    add({ route: '/companies/' + cid + '/edit', name: '编辑主体' });
  }
  add({ route: '/subscriptions', name: '订阅规则' });
  add({ route: '/subscriptions/new', name: '新建订阅' });
  if (subs.length) add({ route: '/subscriptions/' + subs[0].id + '/edit', name: '编辑订阅' });
  add({ route: '/accounts', name: '平台账号与 CA' });
  add({ route: '/accounts/new', name: '新建平台账号' });
  if (accounts.length) add({ route: '/accounts/' + accounts[0].id + '/edit', name: '编辑平台账号' });
  add({ route: '/stats', name: '数据看板' });
  add({ route: '/sources', name: '采集来源' });
  add({ route: '/sources/new', name: '新建采集来源' });
  if (sources.length) add({ route: '/sources/' + sources[0].id, name: '采集来源详情' });
  add({ route: '/notifications', name: '通知中心' });
  add({ route: '/account', name: '我的账号' });
  add({ route: '/settings', name: '系统设置（重定向）' });
  add({ route: '/settings/llm', name: 'AI 模型' });
  add({ route: '/settings/crawl', name: '采集与提醒' });
  add({ route: '/settings/notify', name: '群机器人推送' });
  add({ route: '/settings/users', name: '用户与角色' });
  add({ route: '/settings/audit', name: '操作日志' });

  const page = await ctx.newPage();
  let currentRoute = '';
  page.on('console', (m) => {
    if (m.type() === 'error') report.console_errors.push({ route: currentRoute, text: m.text() });
  });
  page.on('pageerror', (e) => report.page_errors.push({ route: currentRoute, text: e.message }));
  page.on('response', (resp) => {
    if (resp.status() >= 400 && !resp.url().includes('favicon')) {
      report.http_errors.push({ route: currentRoute, status: resp.status(), url: resp.url() });
    }
  });

  for (const r of routes) {
    currentRoute = r.route;
    let status = 0;
    try {
      const resp = await page.goto(BASE + r.route, { waitUntil: 'networkidle', timeout: 30000 });
      status = resp ? resp.status() : 0;
    } catch (e) {
      report.page_errors.push({ route: r.route, text: 'GOTO ' + e.message });
    }
    await page.waitForTimeout(700);
    const url = page.url();
    const title = await page.title();
    const text = (await page.locator('body').innerText()).slice(0, 300);
    const shot = safeName(r.route) + '.png';
    await page.screenshot({ path: path.join(OUT_DIR, shot), fullPage: false });
    const info = await page.evaluate(() => {
      const overflow = document.documentElement.scrollWidth > window.innerWidth + 2;
      const railItems = document.querySelectorAll('.rail .rail-item').length;
      const subitems = document.querySelectorAll('.subpanel .subitem').length;
      const railBg = document.querySelector('.rail') ? getComputedStyle(document.querySelector('.rail')).backgroundColor : '';
      const topbars = document.querySelectorAll('.topbar .page-title').length;
      const h2s = Array.from(document.querySelectorAll('.content h2')).map((x) => x.innerText.trim()).filter(Boolean);
      return { overflow, railItems, subitems, railBg, topbars, h2s };
    });
    if (!report.layout.shell) report.layout.shell = { railItems: info.railItems, railBg: info.railBg, topbars: info.topbars };
    if (info.overflow) report.overflow.push(r.route);
    const pageInfo = {
      route: r.route, name: r.name, status, final_url: url, title,
      screenshot: shot, overflow: info.overflow, railItems: info.railItems,
      subitems: info.subitems, h2s: info.h2s, text,
    };
    report.pages.push(pageInfo);
    report.pages_checked += 1;
    console.log('CHECK', r.route, status, url, info.overflow ? 'OVERFLOW' : '');
  }

  // 3) 1920 宽屏工作台与标书编辑
  {
    await page.setViewportSize({ width: 1920, height: 1000 });
    for (const r of [{ route: '/dashboard', file: 'dashboard-1920.png' }, { route: pid ? '/projects/' + pid + '/bid' : '/projects', file: 'bid-1920.png' }]) {
      currentRoute = r.route + '@1920';
      try { await page.goto(BASE + r.route, { waitUntil: 'networkidle', timeout: 30000 }); } catch (e) { /* ignore */ }
      await page.waitForTimeout(800);
      await page.screenshot({ path: path.join(OUT_DIR, r.file), fullPage: false });
    }
    await page.setViewportSize({ width: 1440, height: 950 });
  }

  // 4) 窄屏 1280 检查主要页面横向溢出
  {
    await page.setViewportSize({ width: 1280, height: 900 });
    for (const route of ['/dashboard', '/notices', '/projects', '/library', '/stats', '/settings/llm', '/settings/audit']) {
      currentRoute = route + '@1280';
      try { await page.goto(BASE + route, { waitUntil: 'networkidle', timeout: 30000 }); } catch (e) { /* ignore */ }
      await page.waitForTimeout(500);
      const ov = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 2);
      if (ov) report.overflow.push(route + '@1280');
      await page.screenshot({ path: path.join(OUT_DIR, safeName(route) + '-1280.png'), fullPage: false });
    }
  }

  report.finished_at = new Date().toISOString();
  fs.writeFileSync(REPORT, JSON.stringify(report, null, 2));
  console.log('UI pages checked:', report.pages_checked, 'console errors:', report.console_errors.length, 'page errors:', report.page_errors.length, 'overflow:', report.overflow.length);
  await browser.close();
}

main().catch((e) => {
  console.error(e);
  try { fs.writeFileSync(REPORT, JSON.stringify(Object.assign(report, { fatal: String(e && e.stack || e) }), null, 2)); } catch (x) { /* ignore */ }
  process.exit(1);
});
