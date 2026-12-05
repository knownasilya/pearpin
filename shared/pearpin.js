// The core of pearpin. It runs inside the Android app's Bare worklet, and in
// Node for tests and for test/fake-friend.js.
//
// A phone listens on its own HyperDHT key and keeps one connection to each
// friend: the phone with the lower key dials and redials, the other one waits
// (see shared/protocol.js). The host (Android or a test) gives it a plain JSON
// state object and a save() function, feeds it this phone's location with
// setLocation(), and gets events through emit().
import DHT from 'hyperdht'
import b4a from 'b4a'
import crypto from 'hypercore-crypto'
import { onJSON, writeJSON } from './lines.js'
import { cleanFix, cleanName, decodeInvite, encodeInvite, fromHex, opened, toHex } from './protocol.js'

const INVITE_TTL = 10 * 60 * 1000
const PAIR_TIMEOUT = 30_000
const HELLO_TIMEOUT = 15_000
const MIN_RETRY = 1_000
const MAX_RETRY = 30_000
// A friend can ask for a fresh fix this often.
const LOCATE_EVERY = 20_000
// Opening the app asks every friend for a fix, at most this often...
const LOCATE_ALL_EVERY = 60_000
// ...and friends who connect this soon after are asked too.
const LOCATE_ALL_WINDOW = 2 * 60_000
// A ping to an offline friend waits this long for them.
const PING_TTL = 60 * 60 * 1000
// Pings from one friend closer together than this make one notification.
const PING_EVERY = 5_000

export class Pearpin {
  constructor ({ dht, state = {}, save = noop, emit = noop, name = '' }) {
    this.dht = dht
    this.state = {
      seed: state.seed || toHex(crypto.randomBytes(32)),
      paused: state.paused === true,
      me: cleanFix(state.me),
      friends: Array.isArray(state.friends) ? state.friends.map(cleanFriend).filter(Boolean) : [],
      // Pings not acked yet: { id, to, at }
      outbox: Array.isArray(state.outbox) ? state.outbox.filter(cleanPing) : []
    }
    this._save = save
    this.emit = emit
    this.keyPair = DHT.keyPair(fromHex(this.state.seed))
    this.name = cleanName(name)
    this.links = new Map() // friend key -> Link
    this.heardPings = new Map() // ping id -> when, so a resend does not notify twice
    this.locatedAll = 0 // when the app last asked every friend for a fix
    this.invitation = null // { token, code, timer } while an invite is open
    this.server = null
    this.started = false

    // A new network (Wi-Fi to mobile data, say) is worth an instant redial.
    this._onnetworkchange = () => {
      for (const link of this.links.values()) link.kick()
    }

    if (!state.seed) this.save()
  }

  get publicKey () {
    return this.keyPair.publicKey
  }

  get key () {
    return toHex(this.keyPair.publicKey)
  }

  save () {
    this._save(this.state)
  }

  async start () {
    this.started = true
    this.server = this.dht.createServer({
      // true means: refuse. Strangers only get in while an invite is open.
      firewall: (remotePublicKey) => !this.invitation && !this.findFriend(toHex(remotePublicKey))
    }, (conn) => this._onconnection(conn))

    await this.server.listen(this.keyPair)
    this.dht.on('network-change', this._onnetworkchange)
    for (const friend of this.state.friends) this._link(friend)
    this.emit({ type: 'ready', publicKey: this.key, ...this.snapshot() })
  }

  async stop () {
    this.started = false
    this.cancelInvite()
    this.dht.off('network-change', this._onnetworkchange)
    for (const link of this.links.values()) link.close()
    this.links.clear()
    if (this.server) await this.server.close()
  }

  snapshot () {
    return {
      name: this.name,
      paused: this.state.paused,
      me: this.state.me,
      invite: this.invitation ? this.invitation.code : null,
      friends: this.state.friends.map((f) => this._public(f))
    }
  }

  findFriend (publicKey) {
    return this.state.friends.find((f) => f.publicKey === publicKey) || null
  }

  // Whether this phone shows its location to a friend right now.
  sharesWith (friend) {
    return !this.state.paused && friend.sharing
  }

  // --- Commands from the app ---------------------------------------------

  // Open a one-time invite. Whoever scans the code within the TTL becomes a
  // friend. Returns the code to show as a QR code.
  invite (ttl = INVITE_TTL) {
    this.cancelInvite()

    const token = crypto.randomBytes(16)
    const code = encodeInvite(this.publicKey, token)
    const timer = setTimeout(() => this.cancelInvite(), ttl)
    this.invitation = { token, code, timer }
    this.emit({ type: 'invite', code })
    this._emitState()
    return code
  }

  cancelInvite () {
    if (!this.invitation) return
    clearTimeout(this.invitation.timer)
    this.invitation = null
    this._emitState()
  }

  // Scan a friend's invite: dial them and show the token.
  async pair (code, name = this.name) {
    const { publicKey, token } = decodeInvite(code)
    if (b4a.equals(publicKey, this.publicKey)) throw new Error('That is this phone\'s own code')

    const conn = this.dht.connect(publicKey, { keyPair: this.keyPair })
    conn.on('error', noop)

    try {
      await opened(conn)

      const answer = await new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error('Pairing timed out')), PAIR_TIMEOUT)
        onJSON(conn, (msg) => {
          clearTimeout(timer)
          resolve(msg)
        })
        conn.once('close', () => {
          clearTimeout(timer)
          reject(new Error('Your friend\'s phone closed the connection'))
        })
        writeJSON(conn, { type: 'pair', token: toHex(token), name: cleanName(name) || 'friend' })
      })

      if (answer.type !== 'paired') throw new Error(answer.error || 'Pairing refused')

      const friend = this._addFriend(toHex(publicKey), answer.name)
      this.emit({ type: 'paired', friend: this._public(friend) })
      return friend
    } finally {
      conn.end()
    }
  }

  // The name friends see for this phone.
  setName (name) {
    const clean = cleanName(name)
    if (!clean || clean === this.name) return
    this.name = clean
    for (const link of this.links.values()) link.send({ type: 'name', name: clean })
    this._emitState()
  }

  // This phone's location, from the app. Older fixes than the last are dropped.
  setLocation (fix) {
    const next = cleanFix(fix)
    if (!next) return false
    if (this.state.me && next.at < this.state.me.at) return false

    this.state.me = next
    this.save()
    for (const link of this.links.values()) {
      if (this.sharesWith(link.friend)) link.send({ type: 'loc', ...next })
    }
    this._emitState()
    return true
  }

  // Start or stop sharing with one friend.
  share (publicKey, on) {
    const friend = this.findFriend(publicKey)
    if (!friend || friend.sharing === on) return false

    const before = this.sharesWith(friend)
    friend.sharing = on
    this.save()
    if (before !== this.sharesWith(friend)) this._announce(friend)
    this._emitState()
    return true
  }

  // Stop (or resume) sharing with everyone at once. Per-friend choices stay.
  pause (on) {
    if (this.state.paused === on) return false

    const before = this.state.friends.map((f) => this.sharesWith(f))
    this.state.paused = on
    this.save()
    this.state.friends.forEach((f, i) => {
      if (before[i] !== this.sharesWith(f)) this._announce(f)
    })
    this._emitState()
    return true
  }

  // Ask a friend's phone for a fresh fix.
  locate (publicKey) {
    const link = this.links.get(publicKey)
    if (!link || !link.connected) return false
    link.send({ type: 'locate' })
    return true
  }

  // The app was opened: ask every friend who shares with us for a fresh fix,
  // once. Phones only find their location when asked (or while their own
  // app is open), so nothing runs all day. Returns how many were asked now.
  locateAll () {
    const now = Date.now()
    if (now - this.locatedAll < LOCATE_ALL_EVERY) return 0
    this.locatedAll = now

    let asked = 0
    for (const link of this.links.values()) {
      if (!link.connected || !link.friend.theirSharing) continue
      link.send({ type: 'locate' })
      link.askedAt = now
      asked++
    }
    return asked
  }

  // Nudge a friend: their phone shows a notification. Goes now when they are
  // connected, else when they come back (within PING_TTL). Returns its id.
  ping (publicKey) {
    const friend = this.findFriend(publicKey)
    if (!friend) return null

    const ping = { id: toHex(crypto.randomBytes(8)), to: publicKey, at: Date.now() }
    this.state.outbox.push(ping)
    this.save()
    this.links.get(publicKey)?.send({ type: 'ping', id: ping.id, at: ping.at })
    this._emitState()
    return ping.id
  }

  // Remove a friend on both phones (theirs as soon as it is reachable now).
  unpair (publicKey) {
    const link = this.links.get(publicKey)
    if (link) {
      link.send({ type: 'unpaired' })
      link.finish()
    }
    this.links.delete(publicKey)
    this.state.friends = this.state.friends.filter((f) => f.publicKey !== publicKey)
    this.state.outbox = this.state.outbox.filter((p) => p.to !== publicKey)
    this.save()
    this._emitState()
  }

  // --- Internals ---------------------------------------------------------

  _addFriend (publicKey, name) {
    const existing = this.findFriend(publicKey)
    const friend = existing || {
      publicKey,
      name: '',
      pairedAt: Date.now(),
      sharing: true, // pairing is the consent: both share from the start
      theirSharing: true,
      location: null,
      seenAt: null
    }
    friend.name = cleanName(name) || friend.name || 'friend'

    if (!existing) this.state.friends.push(friend)
    this.save()

    this.links.get(publicKey)?.close()
    if (this.started) this._link(friend)
    this._emitState()
    return friend
  }

  _link (friend) {
    const link = new Link(this, friend)
    this.links.set(friend.publicKey, link)
    link.run()
  }

  // Tell a friend whether we share now, with a fix when we do.
  _announce (friend) {
    const link = this.links.get(friend.publicKey)
    if (!link) return
    const on = this.sharesWith(friend)
    link.send({ type: 'sharing', on })
    if (on && this.state.me) link.send({ type: 'loc', ...this.state.me })
  }

  _onconnection (conn) {
    conn.on('error', noop)
    const remote = toHex(conn.remotePublicKey)

    const link = this.links.get(remote)
    if (link) return link.use(conn)
    if (!this.invitation) return conn.destroy()

    // A stranger: the first frame has to be a pair with the invite token.
    const timer = setTimeout(() => conn.destroy(), HELLO_TIMEOUT)
    let seen = false
    onJSON(conn, (frame) => {
      if (seen) return
      seen = true
      clearTimeout(timer)
      this._onpair(conn, remote, frame)
    })
    conn.once('close', () => clearTimeout(timer))
  }

  _onpair (conn, remote, frame) {
    const inv = this.invitation
    const token = typeof frame.token === 'string' && /^[0-9a-f]{32}$/i.test(frame.token) ? fromHex(frame.token) : null

    if (!inv || frame.type !== 'pair' || !token || !b4a.equals(token, inv.token)) {
      writeJSON(conn, { type: 'error', error: 'Wrong or expired invite code' })
      conn.end()
      return
    }

    // An invite is good for one friend.
    clearTimeout(inv.timer)
    this.invitation = null

    writeJSON(conn, { type: 'paired', name: this.name || 'friend' })
    conn.end()

    const friend = this._addFriend(remote, frame.name)
    this.emit({ type: 'paired', friend: this._public(friend) })
  }

  _onopen (link) {
    const { friend } = link
    friend.seenAt = Date.now()
    const on = this.sharesWith(friend)
    link.send({ type: 'hello', name: this.name || undefined, sharing: on })
    if (on && this.state.me) link.send({ type: 'loc', ...this.state.me })

    // The app was opened a moment ago and this friend was not there yet.
    const now = Date.now()
    if (now - this.locatedAll < LOCATE_ALL_WINDOW && link.askedAt < this.locatedAll && friend.theirSharing) {
      link.send({ type: 'locate' })
      link.askedAt = now
    }

    // Pings sent while they were away.
    const before = this.state.outbox.length
    this.state.outbox = this.state.outbox.filter((p) => now - p.at < PING_TTL)
    if (this.state.outbox.length !== before) this.save()
    for (const p of this.state.outbox) {
      if (p.to === friend.publicKey) link.send({ type: 'ping', id: p.id, at: p.at })
    }
    this._emitState()
  }

  _onframe (link, frame) {
    const { friend } = link
    friend.seenAt = Date.now()

    switch (frame.type) {
      case 'pair': return this._onpair(link.conn, friend.publicKey, frame)
      case 'hello': {
        const name = cleanName(frame.name)
        if (name) friend.name = name
        this._theirSharing(friend, frame.sharing !== false)
        break
      }
      case 'name': {
        const name = cleanName(frame.name)
        if (!name) return
        friend.name = name
        break
      }
      case 'sharing':
        this._theirSharing(friend, frame.on === true)
        break
      case 'loc': {
        const fix = cleanFix(frame)
        if (!fix) return
        if (friend.location && fix.at < friend.location.at) return
        friend.theirSharing = true
        friend.location = fix
        break
      }
      case 'locate': {
        if (!this.sharesWith(friend)) return
        const now = Date.now()
        if (now - link.lastLocate < LOCATE_EVERY) return
        link.lastLocate = now
        // Send what we have now; the app follows with a fresh fix.
        if (this.state.me) link.send({ type: 'loc', ...this.state.me })
        this.emit({ type: 'locate', publicKey: friend.publicKey, name: friend.name })
        return
      }
      case 'ping': {
        if (typeof frame.id !== 'string' || frame.id.length > 64) return
        link.send({ type: 'ack', id: frame.id })
        const now = Date.now()
        for (const [id, at] of this.heardPings) if (now - at > PING_TTL) this.heardPings.delete(id)
        if (this.heardPings.has(frame.id)) return
        this.heardPings.set(frame.id, now)
        if (now - link.lastPing < PING_EVERY) return
        link.lastPing = now
        this.emit({ type: 'ping', publicKey: friend.publicKey, name: friend.name, at: now })
        return
      }
      case 'ack': {
        const i = this.state.outbox.findIndex((p) => p.id === frame.id && p.to === friend.publicKey)
        if (i === -1) return
        this.state.outbox.splice(i, 1)
        this.save()
        this.emit({ type: 'pinged', publicKey: friend.publicKey, name: friend.name, id: frame.id })
        this._emitState()
        return
      }
      case 'unpaired': {
        const { publicKey, name } = friend
        link.close()
        this.links.delete(publicKey)
        this.state.friends = this.state.friends.filter((f) => f.publicKey !== publicKey)
        this.state.outbox = this.state.outbox.filter((p) => p.to !== publicKey)
        this.save()
        this.emit({ type: 'removed', publicKey, name })
        this._emitState()
        return
      }
      default:
        return
    }

    this.save()
    this._emitState()
  }

  // When a friend stops sharing, their last location is forgotten here too.
  _theirSharing (friend, on) {
    friend.theirSharing = on
    if (!on) friend.location = null
  }

  _public (friend) {
    return {
      ...friend,
      connected: this.links.get(friend.publicKey)?.connected || false,
      // A ping to them that has not arrived yet.
      pinging: this.state.outbox.some((p) => p.to === friend.publicKey)
    }
  }

  _emitState () {
    this.emit({ type: 'state', ...this.snapshot() })
  }
}

// The connection to one friend. The dialing side redials with backoff; the
// other side only takes incoming connections (use()).
class Link {
  constructor (pin, friend) {
    this.pin = pin
    this.friend = friend
    this.dialer = pin.key < friend.publicKey
    this.conn = null
    this.connected = false
    this.closing = false
    this.delay = MIN_RETRY
    this.wake = null
    this.lastLocate = 0
    this.lastPing = 0
    this.askedAt = 0 // when locateAll last asked this friend
  }

  send (frame) {
    if (this.connected) writeJSON(this.conn, frame)
  }

  // Take an open connection. A newer one replaces an older one.
  use (conn) {
    if (this.closing) return conn.destroy()
    if (this.conn && this.conn !== conn) this.conn.destroy()

    this.conn = conn
    this.connected = true
    this.delay = MIN_RETRY
    onJSON(conn, (frame) => {
      if (this.conn === conn) this.pin._onframe(this, frame)
    })
    conn.once('close', () => {
      if (this.conn !== conn) return
      this.conn = null
      this.connected = false
      if (!this.closing) this.pin._emitState()
      if (this.wake) this.wake()
    })
    this.pin._onopen(this)
  }

  kick () {
    this.delay = MIN_RETRY
    if (this.wake) this.wake()
  }

  close () {
    this.closing = true
    if (this.conn) this.conn.destroy()
    if (this.wake) this.wake()
  }

  // Close after what was sent so far has gone out.
  finish () {
    this.closing = true
    const conn = this.conn
    if (conn) {
      conn.end()
      setTimeout(() => conn.destroy(), 2000).unref?.()
    }
    if (this.wake) this.wake()
  }

  async run () {
    if (!this.dialer) return
    const { pin, friend } = this

    while (!this.closing) {
      if (!this.connected) {
        const conn = pin.dht.connect(fromHex(friend.publicKey), { keyPair: pin.keyPair })
        conn.on('error', noop)

        try {
          await opened(conn)
          if (this.closing) {
            conn.destroy()
            break
          }
          this.use(conn)
          if (!conn.destroyed) await new Promise((resolve) => conn.once('close', resolve))
        } catch {
          // Friend offline or unreachable; try again below.
          conn.destroy()
        }
        if (this.closing) break
      }

      // Wait out the backoff, or for the incoming connection to drop.
      await new Promise((resolve) => {
        this.wake = resolve
        if (!this.connected) this.timer = setTimeout(resolve, this.delay)
      })
      clearTimeout(this.timer)
      this.wake = null
      if (!this.connected) this.delay = Math.min(this.delay * 2, MAX_RETRY)
    }
  }
}

function cleanFriend (f) {
  if (!f || typeof f.publicKey !== 'string' || !/^[0-9a-f]{64}$/.test(f.publicKey)) return null
  return {
    publicKey: f.publicKey,
    name: cleanName(f.name) || 'friend',
    pairedAt: typeof f.pairedAt === 'number' ? f.pairedAt : Date.now(),
    sharing: f.sharing !== false,
    theirSharing: f.theirSharing !== false,
    location: cleanFix(f.location),
    seenAt: typeof f.seenAt === 'number' ? f.seenAt : null
  }
}

function cleanPing (p) {
  return p && typeof p.id === 'string' && typeof p.to === 'string' && typeof p.at === 'number'
}

function noop () {}
