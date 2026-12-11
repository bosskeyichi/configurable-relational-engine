// 真实浏览器从局域网IP访问前端，验证跨设备可达与首页渲染。
import { chromium } from 'playwright'
const LAN = 'http://10.250.0.229:5173/'
const browser = await chromium.launch({ headless: true })
const ctx = await browser.newContext({ viewport: { width: 1366, height: 768 }, userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120 LAN-Device-Probe' })
const page = await ctx.newPage()
const errs = []
page.on('console', m => { if (m.type() === 'error') errs.push(m.text().slice(0,150)) })
const resp = await page.goto(LAN, { waitUntil: 'domcontentloaded', timeout: 15000 })
await page.waitForTimeout(1500)
console.log('HTTP=' + (resp && resp.status()))
console.log('TITLE=' + await page.title())
console.log('URL=' + page.url())
console.log('BODY_LEN=' + (await page.locator('body').innerText()).length)
console.log('BODY_HEAD=' + (await page.locator('body').innerText()).slice(0,200).replace(/\n/g,' | '))
console.log('CONSOLE_ERRORS=' + JSON.stringify(errs.slice(0,5)))
await page.screenshot({ path: 'D:/zuoye/xiang_mu/docs/lan-access-home.png', fullPage: false })
console.log('SCREENSHOT=docs/lan-access-home.png')
await browser.close()
