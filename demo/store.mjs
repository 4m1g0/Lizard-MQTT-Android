// Pictures for the shop and the README, from those of TourTest: node demo/store.mjs <desktop repository> <folder with en/ and es/>
import { createRequire } from 'node:module'
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
const [desktop, from] = process.argv.slice(2), out = join(import.meta.dirname, '../docs/store')
const { chromium } = createRequire(join(desktop, 'package.json'))('playwright-core')
const mark = readFileSync(join(desktop, 'branding/mark-dark.svg'), 'utf8'), icon = readFileSync(join(desktop, 'branding/icon-square.svg'), 'utf8')
const slides = {
  topics: ['Everything your broker says', 'All the topics, live, with their last value', 'Todo lo que dice tu broker', 'Todos los topics, en vivo, con su último valor'],
  fields: ['Protobuf, decoded', 'And Kaitai Struct inside its bytes fields', 'Protobuf, decodificado', 'Y Kaitai Struct dentro de sus campos de bytes'],
  bytes: ['Down to the last byte', 'Tap a field and see its bytes, or the other way round', 'Hasta el último byte', 'Toca un campo y verás sus bytes, o al revés'],
  chart: ['Any number, on a chart', 'Even the ones hidden inside a binary frame', 'Cualquier número, en una gráfica', 'Hasta los que van dentro de una trama binaria'],
  answer: ['Ask and get the answer', 'Write JSON, send Protobuf, wait for the reply', 'Pregunta y recibe la respuesta', 'Escribe JSON, envía Protobuf y espera la respuesta'],
  rule: ['One rule for each topic', 'Set it once and every message is decoded', 'Una regla para cada topic', 'Configúrala una vez y se decodifica cada mensaje'],
  difference: ['What has changed?', 'Field by field, against the message before', '¿Qué ha cambiado?', 'Campo a campo, frente al mensaje anterior'],
  log: ['The whole conversation', 'Every message in order, with filters and export', 'La conversación entera', 'Cada mensaje en orden, con filtros y exportación'],
}
const uri = (file) => 'data:image/png;base64,' + readFileSync(file).toString('base64')
const base = `*{margin:0;box-sizing:border-box}body{font-family:Inter,Roboto,'Noto Sans',sans-serif;color:#eef2fb;overflow:hidden;
  background:radial-gradient(900px 700px at 85% 8%,#4a33844d,transparent),radial-gradient(900px 800px at 5% 95%,#1f6b474d,transparent),#0b111e}`
// The bars of the phone are cut: they show the notifications of its owner.
const TOP = 96, BOTTOM = 140
const screen = (file, w) => { const h = Math.round(w * (2712 - TOP - BOTTOM) / 1220)
  return `<div style="width:${w}px;height:${h}px;overflow:hidden;border-radius:${w * .05}px"><img src="${uri(file)}" style="width:${w}px;margin-top:${-w * TOP / 1220}px"></div>` }
const framed = (file, w) => `<div style="padding:${w * .016}px;border-radius:${w * .066}px;background:#26324c;box-shadow:0 30px 90px #000a,0 0 0 1px #3c4b6d">${screen(file, w)}</div>`
const browser = await chromium.launch({ executablePath: process.env.CHROME ?? '/usr/bin/google-chrome', args: ['--no-sandbox'] })
async function shoot(file, width, height, html) {
  const page = await browser.newPage({ viewport: { width, height } })
  await page.setContent(`<style>${base}</style><body style="width:${width}px;height:${height}px">${html}`)
  await page.waitForTimeout(150)
  writeFileSync(file, await page.screenshot())
  await page.close()
}
for (const [i, lang] of ['en', 'es'].entries()) {
  const dir = join(out, lang); mkdirSync(dir, { recursive: true })
  let n = 0
  for (const [name, texts] of Object.entries(slides)) await shoot(join(dir, `${++n}-${name}.png`), 1080, 1920, `
    <div style="height:318px;display:flex;flex-direction:column;justify-content:center;align-items:center;text-align:center;padding:26px 60px 0">
      <h1 style="font-size:${texts[i * 2].length > 27 ? 62 : 70}px;letter-spacing:-1.5px;line-height:1.1">${texts[i * 2]}</h1>
      <p style="font-size:35px;color:#a9b6d3;margin-top:20px;line-height:1.3">${texts[i * 2 + 1]}</p></div>
    <div style="display:flex;justify-content:center">${framed(join(from, lang, name + '.png'), 740)}</div>`)
  await shoot(join(out, lang, 'feature.png'), 1024, 500, `
    <div style="position:absolute;left:56px;top:0;height:500px;width:470px;display:flex;flex-direction:column;justify-content:center">
      <div class="m" style="height:118px;margin-left:-8px">${mark.replace('<svg', '<svg style="height:118px;width:auto"')}</div>
      <h1 style="font-size:60px;letter-spacing:-1.5px;margin-top:20px">Lizard MQTT</h1>
      <p style="font-size:25px;color:#a9b6d3;margin-top:12px;line-height:1.35">${i ? 'Depura MQTT desde el móvil: texto, binario, Protobuf y Kaitai' : 'Debug MQTT from your phone: text, binary, Protobuf and Kaitai'}</p></div>
    <div style="position:absolute;left:545px;top:52px;transform:rotate(-4deg)">${framed(join(from, lang, 'fields.png'), 225)}</div>
    <div style="position:absolute;left:775px;top:24px;transform:rotate(4deg)">${framed(join(from, lang, 'chart.png'), 225)}</div>`)
}
await shoot(join(out, 'icon.png'), 512, 512, icon.replace('<svg', '<svg style="width:512px;height:512px;display:block"'))
await shoot(join(out, '../img/screens.png'), 1640, 830, `<div style="display:flex;gap:26px;justify-content:center;padding-top:20px">${
  ['topics', 'fields', 'bytes', 'chart'].map((n) => framed(join(from, 'en', n + '.png'), 368)).join('')}</div>`)
await shoot(join(out, '../img/more.png'), 1640, 830, `<div style="display:flex;gap:26px;justify-content:center;padding-top:20px">${
  ['answer', 'rule', 'difference', 'log'].map((n) => framed(join(from, 'en', n + '.png'), 368)).join('')}</div>`)
await browser.close()
