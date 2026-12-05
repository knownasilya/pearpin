import test from 'brittle'
import createTestnet from 'hyperdht/testnet.js'
import DHT from 'hyperdht'
import { Pearpin } from '../shared/pearpin.js'
import { cleanFix, decodeInvite } from '../shared/protocol.js'

async function setup (t) {
  const testnet = await createTestnet(3, t.teardown)
  const node = () => {
    // Loopback only: some sandboxes drop UDP between local interfaces.
    const dht = new DHT({ bootstrap: testnet.bootstrap, host: '127.0.0.1' })
    t.teardown(() => dht.destroy(), { order: Infinity })
    return dht
  }

  const phone = async (name, state) => {
    const events = []
    const pin = new Pearpin({ dht: node(), name, state, emit: (e) => events.push(e) })
    await pin.start()
    t.teardown(() => pin.stop())
    return { pin, events }
  }

  return { phone }
}

async function friends (t) {
  const { phone } = await setup(t)
  const a = await phone('Ana')
  const b = await phone('Ben')

  const code = a.pin.invite()
  await b.pin.pair(code)
  await waitFor(() => connected(a.pin, b.pin) && connected(b.pin, a.pin))
  return { a, b, phone }
}

const fix = (lat, lon, at = Date.now()) => ({ lat, lon, acc: 12, at })

test('an invite makes two phones friends, connected both ways', async (t) => {
  const { a, b } = await friends(t)

  t.is(a.pin.state.friends.length, 1)
  t.is(b.pin.state.friends.length, 1)
  t.is(a.pin.state.friends[0].name, 'Ben')
  t.is(b.pin.state.friends[0].name, 'Ana')
  t.ok(a.pin.state.friends[0].sharing, 'sharing starts on')
  t.ok(a.events.some((e) => e.type === 'paired'))
  t.ok(b.events.some((e) => e.type === 'paired'))
  t.is(a.pin.invitation, null, 'an invite is good for one friend')
})

test('a wrong invite token is refused', async (t) => {
  const { phone } = await setup(t)
  const a = await phone('Ana')
  const b = await phone('Ben')

  const code = a.pin.invite()
  const forged = code.slice(0, -4) + (code.endsWith('0000') ? '1111' : '0000')

  await t.exception(b.pin.pair(forged), /Wrong or expired invite code/)
  t.is(a.pin.state.friends.length, 0)
  t.is(b.pin.state.friends.length, 0)
})

test('a closed invite lets nobody in', async (t) => {
  const { phone } = await setup(t)
  const a = await phone('Ana')
  const b = await phone('Ben')

  const code = a.pin.invite()
  a.pin.cancelInvite()

  await t.exception(b.pin.pair(code))
  t.is(a.pin.state.friends.length, 0)
})

test('your own invite code is refused', async (t) => {
  const { phone } = await setup(t)
  const a = await phone('Ana')
  await t.exception(a.pin.pair(a.pin.invite()), /own code/)
})

test('locations flow both ways', async (t) => {
  const { a, b } = await friends(t)

  a.pin.setLocation(fix(52.52, 13.405))
  b.pin.setLocation(fix(48.8566, 2.3522))

  await waitFor(() => friendOf(b.pin).location?.lat === 52.52)
  await waitFor(() => friendOf(a.pin).location?.lat === 48.8566)
  t.is(friendOf(b.pin).location.lon, 13.405)
  t.is(friendOf(b.pin).location.acc, 12)
})

test('an older fix does not replace a newer one', async (t) => {
  const { a, b } = await friends(t)

  const now = Date.now()
  a.pin.setLocation(fix(1, 1, now))
  await waitFor(() => friendOf(b.pin).location?.lat === 1)

  t.absent(a.pin.setLocation(fix(2, 2, now - 1000)))
  a.pin.setLocation(fix(3, 3, now + 1000))
  await waitFor(() => friendOf(b.pin).location?.lat === 3)
  t.pass('newer fix arrived')
})

test('a friend gets the last fix on connect', async (t) => {
  const { phone } = await setup(t)
  const a = await phone('Ana')
  const b = await phone('Ben')

  a.pin.setLocation(fix(10, 20))
  await b.pin.pair(a.pin.invite())

  await waitFor(() => friendOf(b.pin).location?.lat === 10)
  t.pass('location sent when the link opened')
})

test('stopping sharing with one friend makes them forget you', async (t) => {
  const { a, b } = await friends(t)

  a.pin.setLocation(fix(1, 2))
  await waitFor(() => friendOf(b.pin).location !== null)

  a.pin.share(b.pin.key, false)
  await waitFor(() => friendOf(b.pin).theirSharing === false)
  t.is(friendOf(b.pin).location, null)

  a.pin.setLocation(fix(5, 6))
  await sleep(300)
  t.is(friendOf(b.pin).location, null, 'no more updates')

  a.pin.share(b.pin.key, true)
  await waitFor(() => friendOf(b.pin).location?.lat === 5)
  t.ok(friendOf(b.pin).theirSharing)
})

test('pause stops sharing with everyone and resume brings it back', async (t) => {
  const { a, b } = await friends(t)

  a.pin.setLocation(fix(1, 2))
  await waitFor(() => friendOf(b.pin).location !== null)

  a.pin.pause(true)
  await waitFor(() => friendOf(b.pin).location === null)
  t.ok(friendOf(a.pin).sharing, 'per-friend choice is kept')

  a.pin.pause(false)
  await waitFor(() => friendOf(b.pin).location?.lat === 1)
  t.pass('resumed')
})

test('the paused state holds across a reconnect', async (t) => {
  const { a, b } = await friends(t)

  a.pin.setLocation(fix(1, 2))
  a.pin.pause(true)
  await waitFor(() => friendOf(b.pin).theirSharing === false)

  a.pin.links.get(b.pin.key).conn.destroy()
  await sleep(100)
  await waitFor(() => connected(a.pin, b.pin) && connected(b.pin, a.pin))
  await sleep(200)
  t.is(friendOf(b.pin).location, null)
  t.is(friendOf(b.pin).theirSharing, false)
})

test('locate asks the friend phone for a fresh fix', async (t) => {
  const { a, b } = await friends(t)

  t.ok(b.pin.locate(a.pin.key))
  await waitFor(() => a.events.some((e) => e.type === 'locate'))
  const ev = a.events.find((e) => e.type === 'locate')
  t.is(ev.publicKey, b.pin.key)
  t.is(ev.name, 'Ben')

  // Rate limited.
  b.pin.locate(a.pin.key)
  await sleep(300)
  t.is(a.events.filter((e) => e.type === 'locate').length, 1)
})

test('opening the app asks every friend once, not again right away', async (t) => {
  const { phone } = await setup(t)
  const a = await phone('Ana')
  const b = await phone('Ben')
  const c = await phone('Cleo')
  await b.pin.pair(a.pin.invite())
  await c.pin.pair(a.pin.invite())
  await waitFor(() => connected(a.pin, b.pin) && connected(a.pin, c.pin))

  t.is(a.pin.locateAll(), 2)
  await waitFor(() => b.events.some((e) => e.type === 'locate') && c.events.some((e) => e.type === 'locate'))

  t.is(a.pin.locateAll(), 0, 'not again within a minute')
  await sleep(300)
  t.is(b.events.filter((e) => e.type === 'locate').length, 1)
})

test('a friend who connects just after the app opened is asked too', async (t) => {
  const { a, b } = await friends(t)

  a.pin.links.get(b.pin.key).conn.destroy()
  await waitFor(() => !connected(a.pin, b.pin))
  t.is(a.pin.locateAll(), 0, 'nobody connected yet')

  await waitFor(() => connected(a.pin, b.pin) && connected(b.pin, a.pin))
  await waitFor(() => b.events.some((e) => e.type === 'locate'))
  t.pass('asked on reconnect')
})

test('locate is ignored when not sharing with that friend', async (t) => {
  const { a, b } = await friends(t)

  a.pin.share(b.pin.key, false)
  b.pin.locate(a.pin.key)
  await sleep(300)
  t.absent(a.events.some((e) => e.type === 'locate'))
})

test('renames reach the friend', async (t) => {
  const { a, b } = await friends(t)

  a.pin.setName('Ana B.')
  await waitFor(() => friendOf(b.pin).name === 'Ana B.')
  t.pass('renamed')
})

test('unpair removes the friend on both phones', async (t) => {
  const { a, b } = await friends(t)

  a.pin.setLocation(fix(1, 2))
  await waitFor(() => friendOf(b.pin).location !== null)

  b.pin.unpair(a.pin.key)
  t.is(b.pin.state.friends.length, 0)
  await waitFor(() => a.pin.state.friends.length === 0)
  t.ok(a.events.some((e) => e.type === 'removed' && e.name === 'Ben'))
})

test('a removed friend cannot connect again', async (t) => {
  const { a, b } = await friends(t)

  a.pin.unpair(b.pin.key)
  await waitFor(() => b.pin.state.friends.length === 0)

  const conn = b.pin.dht.connect(a.pin.publicKey, { keyPair: b.pin.keyPair })
  conn.on('error', () => {})
  t.absent(await conn.opened, 'firewall refused')
})

test('state survives a restart', async (t) => {
  let saved = null
  const events = []
  const dht = new DHT({ bootstrap: [] })
  t.teardown(() => dht.destroy(), { order: Infinity })

  const a = new Pearpin({ dht, name: 'Ana', save: (s) => { saved = JSON.parse(JSON.stringify(s)) }, emit: (e) => events.push(e) })
  a.setLocation(fix(1, 2))
  a.pause(true)

  const again = new Pearpin({ dht, name: 'Ana', state: saved })
  t.is(again.key, a.key)
  t.is(again.state.me.lat, 1)
  t.ok(again.state.paused)
})

test('friends reconnect after a dropped connection', async (t) => {
  const { a, b } = await friends(t)

  const dialer = a.pin.key < b.pin.key ? a.pin : b.pin
  const other = dialer === a.pin ? b.pin : a.pin
  dialer.links.get(other.key).conn.destroy()

  await waitFor(() => !connected(dialer, other))
  await waitFor(() => connected(dialer, other) && connected(other, dialer))
  a.pin.setLocation(fix(7, 8))
  await waitFor(() => friendOf(b.pin).location?.lat === 7)
  t.pass('reconnected')
})

test('a ping reaches the friend once and is acked', async (t) => {
  const { a, b } = await friends(t)

  const id = a.pin.ping(b.pin.key)
  t.ok(id)
  t.ok(a.pin.snapshot().friends[0].pinging, 'pending until acked')

  await waitFor(() => b.events.some((e) => e.type === 'ping'))
  const ping = b.events.find((e) => e.type === 'ping')
  t.is(ping.publicKey, a.pin.key)
  t.is(ping.name, 'Ana')

  await waitFor(() => a.events.some((e) => e.type === 'pinged' && e.id === id))
  t.is(a.pin.state.outbox.length, 0)
  t.absent(a.pin.snapshot().friends[0].pinging)

  // A resend of the same id (lost ack) does not notify again.
  a.pin.links.get(b.pin.key).send({ type: 'ping', id, at: Date.now() })
  await sleep(300)
  t.is(b.events.filter((e) => e.type === 'ping').length, 1)
})

test('pings in a burst make one notification', async (t) => {
  const { a, b } = await friends(t)

  a.pin.ping(b.pin.key)
  a.pin.ping(b.pin.key)
  a.pin.ping(b.pin.key)
  await waitFor(() => a.pin.state.outbox.length === 0)
  t.is(b.events.filter((e) => e.type === 'ping').length, 1)
})

test('a ping to an offline friend goes out when they come back', async (t) => {
  const { phone } = await setup(t)
  const a = await phone('Ana')

  let saved = null
  const bEvents = []
  const testnet = a.pin.dht // same bootstrap for the second Ben
  const b1 = new Pearpin({ dht: newNode(t, testnet), name: 'Ben', save: (s) => { saved = JSON.parse(JSON.stringify(s)) } })
  await b1.start()
  await b1.pair(a.pin.invite())
  await waitFor(() => connected(a.pin, b1))
  await b1.stop()
  await waitFor(() => !connected(a.pin, b1))

  const id = a.pin.ping(b1.key)
  await sleep(300)
  t.is(a.pin.state.outbox.length, 1, 'waits for Ben')

  const b2 = new Pearpin({ dht: newNode(t, testnet), name: 'Ben', state: saved, emit: (e) => bEvents.push(e) })
  await b2.start()
  t.teardown(() => b2.stop())

  await waitFor(() => bEvents.some((e) => e.type === 'ping'), 30_000)
  await waitFor(() => a.pin.state.outbox.length === 0)
  t.ok(a.events.some((e) => e.type === 'pinged' && e.id === id))
})

test('cleanFix keeps sane fixes only', (t) => {
  t.is(cleanFix(null), null)
  t.is(cleanFix({ lat: 91, lon: 0, at: 1 }), null)
  t.is(cleanFix({ lat: 0, lon: 181, at: 1 }), null)
  t.is(cleanFix({ lat: '1', lon: 0, at: 1 }), null)
  t.is(cleanFix({ lat: 1, lon: 1, at: 0 }), null)
  t.alike(cleanFix({ lat: 1, lon: 2, at: 3, acc: -5, battery: 140, evil: 'x' }), { lat: 1, lon: 2, acc: 0, at: 3, battery: 100 })
})

test('decodeInvite rejects junk', (t) => {
  t.exception(() => decodeInvite('hello'), /Not a pearpin invite/)
  t.exception(() => decodeInvite('pearpin1:abc:def'), /Damaged/)
})

// Another DHT node on the same testnet as an existing one.
function newNode (t, dht) {
  const node = new DHT({ bootstrap: dht.bootstrapNodes, host: '127.0.0.1' })
  t.teardown(() => node.destroy(), { order: Infinity })
  return node
}

function friendOf (pin) {
  return pin.state.friends[0]
}

function connected (pin, other) {
  return pin.links.get(other.key)?.connected === true
}

function sleep (ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

async function waitFor (fn, timeout = 15_000) {
  const start = Date.now()
  while (!fn()) {
    if (Date.now() - start > timeout) throw new Error('waitFor timed out')
    await sleep(20)
  }
}
