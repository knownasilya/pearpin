// A pretend friend in the terminal, for trying the app with one phone.
//
//   npm run fake-friend                  show an invite; scan it in the app
//   npm run fake-friend -- pearpin1:...  pair with the app's invite instead
//   --at lat,lon   where to walk   --name NAME   --dir DIR   where to keep state
//   --ping-back S  answer a ping with a ping after S seconds
//
// Once paired it walks a small circle around --at (default: Berlin), sending a
// fix every few seconds, and prints where the phone is. State lives in
// .fake-friend/, so it stays your friend across runs.
import fs from 'node:fs'
import path from 'node:path'
import DHT from 'hyperdht'
import qrcode from 'qrcode-terminal'
import { Pearpin } from '../shared/pearpin.js'

const args = process.argv.slice(2)
const flag = (name, fallback) => {
  const i = args.indexOf(name)
  return i === -1 ? fallback : args.splice(i, 2)[1]
}
const [lat0, lon0] = flag('--at', '52.5200,13.4050').split(',').map(Number)
const name = flag('--name', 'Fake friend')
// When pinged, ping back after this many seconds (off when not given).
const pingBack = Number(flag('--ping-back', '-1'))
const dir = path.resolve(flag('--dir', '.fake-friend'))
const code = args[0]

fs.mkdirSync(dir, { recursive: true })
const file = path.join(dir, 'state.json')
let state = {}
try { state = JSON.parse(fs.readFileSync(file, 'utf8')) } catch {}

const pin = new Pearpin({
  dht: new DHT(),
  name,
  state,
  save: (s) => fs.writeFileSync(file, JSON.stringify(s, null, 2)),
  emit: onevent
})

await pin.start()

if (code) {
  console.log('Pairing...')
  const friend = await pin.pair(code)
  console.log(`Paired with ${friend.name}`)
} else if (!pin.state.friends.length) {
  const invite = pin.invite()
  qrcode.generate(invite, { small: true })
  console.log(`Scan this in pearpin (Add a friend > Scan), or paste:\n\nINVITE ${invite}\n`)
} else {
  console.log(`Friends: ${pin.state.friends.map((f) => f.name).join(', ')}`)
}

let step = 0
setInterval(() => {
  const a = (step++ / 40) * 2 * Math.PI
  pin.setLocation({
    lat: lat0 + 0.004 * Math.sin(a),
    lon: lon0 + 0.006 * Math.cos(a),
    acc: 8,
    speed: 1.4,
    battery: 80 - (step % 60),
    at: Date.now()
  })
}, 5000)

function onevent (e) {
  if (e.type === 'paired') console.log(`Paired with ${e.friend.name}`)
  if (e.type === 'locate') console.log(`${e.name} asked where we are`)
  if (e.type === 'pinged') console.log(`${e.name} got our ping`)
  if (e.type === 'ping') {
    console.log(`${e.name} pinged us`)
    if (pingBack >= 0) setTimeout(() => pin.ping(e.publicKey), pingBack * 1000)
  }
  if (e.type === 'removed') console.log(`${e.name} removed us`)
  if (e.type !== 'state') return
  for (const f of e.friends) {
    const where = f.location ? `${f.location.lat.toFixed(5)}, ${f.location.lon.toFixed(5)} (±${Math.round(f.location.acc)} m)` : (f.theirSharing ? 'no fix yet' : 'not sharing')
    console.log(`  ${f.connected ? '●' : '○'} ${f.name}: ${where}`)
  }
}

process.once('SIGINT', async () => {
  await pin.stop()
  await pin.dht.destroy()
  process.exit(0)
})
