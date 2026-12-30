// Invented greenhouses on a broker of this computer, for the tests of the phone and the pictures. See README.md.
import { createRequire } from 'node:module'
import { spawn, spawnSync } from 'node:child_process'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
const here = import.meta.dirname, tmp = mkdtempSync(join(tmpdir(), 'lizard-demo-'))
// The libraries are those of the desktop version: its folder is the first argument.
const require = createRequire(join(process.argv[2] ?? join(here, '../../Lizard-MQTT'), 'package.json'))
const mqtt = require('mqtt'), pb = require('protobufjs')
const run = (command, ...args) => { const r = spawnSync(command, args, { cwd: tmp }); if (r.status) throw new Error(`${command}: ${r.stderr}`) }

// Ports: 18935 plain, 18936 TLS, 18937 TLS with the name of another host, 18938 with password (ada / right one), 18939 WebSocket.
run('openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-keyout', 'ca.key', '-out', 'ca.pem', '-days', '30', '-subj', '/CN=Lizard demo CA')
for (const [file, host] of [['good', 'localhost'], ['other', 'other.example']]) {
  writeFileSync(join(tmp, 'ext'), `subjectAltName=DNS:${host}`)
  run('openssl', 'req', '-newkey', 'rsa:2048', '-nodes', '-keyout', `${file}.key`, '-out', `${file}.csr`, '-subj', `/CN=${host}`)
  run('openssl', 'x509', '-req', '-in', `${file}.csr`, '-CA', 'ca.pem', '-CAkey', 'ca.key', '-CAcreateserial', '-days', '30', '-out', `${file}.pem`, '-extfile', 'ext')
}
run('mosquitto_passwd', '-b', '-c', 'passwords', 'ada', 'right one')
const open = 'allow_anonymous true', tls = (f) => `${open}\ncertfile ${tmp}/${f}.pem\nkeyfile ${tmp}/${f}.key`
writeFileSync(join(tmp, 'm.conf'), `per_listener_settings true
listener 18935 127.0.0.1\n${open}
listener 18936 127.0.0.1\n${tls('good')}
listener 18937 127.0.0.1\n${tls('other')}
listener 18938 127.0.0.1\nallow_anonymous false\npassword_file ${tmp}/passwords
listener 18939 127.0.0.1\nprotocol websockets\n${open}
`)
const broker = spawn('mosquitto', ['-c', join(tmp, 'm.conf')], { stdio: ['ignore', 'inherit', 'inherit'] })
process.on('exit', () => { broker.kill(); rmSync(tmp, { recursive: true }) })
for (const s of ['SIGTERM', 'SIGINT']) process.on(s, () => process.exit(0))
await new Promise((r) => setTimeout(r, 500))
const root = pb.loadSync(join(here, '../app/src/androidTest/assets/greenhouse.proto'))
const [Status, Command, Answer] = ['Status', 'Command', 'Answer'].map((n) => root.lookupType('greenhouse.' + n))
const c = await mqtt.connectAsync('mqtt://127.0.0.1:18935')
await c.subscribeAsync('greenhouse/+/cmnd/#')
// For the tests of the phone.
c.publish('test/ca', readFileSync(join(tmp, 'ca.pem')), { retain: true })
const mode = { north: 1, south: 2 }
c.on('message', (t, p) => {
  const g = t.split('/')[1], m = Command.decode(p)
  mode[g] = m.mode
  setTimeout(() => c.publish(t.replace('/cmnd/', '/stat/'), Buffer.from(Answer.encode({ accepted: true, mode: m.mode, endsAt: Math.floor(Date.now() / 1000) + m.minutes * 60 }).finish())), 40)
})
let n = 0
const round = (x, digits) => +x.toFixed(digits)
const wave = (k, s) => Math.sin(n / k + s) + 0.25 * Math.sin(n / (k / 3.7) + s * 2)
function tick() {
  n++
  for (const [i, g] of ['north', 'south'].entries()) {
    const soil = Buffer.alloc(6); soil[0] = 0xa5; soil[1] = 3 + i
    soil.writeUInt16BE(Math.round(412 + 60 * wave(17, i)), 2); soil.writeInt16BE(Math.round(1840 + 130 * wave(29, i)), 4)
    c.publish(`greenhouse/${g}/tele/status`, Buffer.from(Status.encode({ temperature: round(23.5 + i * 2 + 2.4 * wave(14, i), 1), humidity: round(61 - i * 8 + 7 * wave(19, i + 2), 1),
      battery: { volts: round(3.92 + 0.06 * wave(40, i), 2), percent: 87 - i * 9, charging: !i }, mode: mode[g], soil }).finish()))
  }
  if (n % 2) c.publish('house/kitchen/climate', JSON.stringify({ temperature: +(21.4 + 0.6 * wave(23, 1)).toFixed(1), humidity: Math.round(48 + 4 * wave(31, 0)), battery: 94 }), { retain: true })
  if (n % 3 === 0) c.publish('house/roof/solar', JSON.stringify({ watts: Math.round(1850 + 400 * wave(16, 2)), today_kwh: +(7.2 + n / 900).toFixed(2), inverter: 'ok' }))
  if (n % 5 === 0) c.publish('house/garage/door', n % 10 ? 'closed' : 'open', { retain: true })
}
setInterval(tick, 700)
console.log('running')
