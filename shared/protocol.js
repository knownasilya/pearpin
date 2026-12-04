// Wire protocol between two pearpin phones.
//
// Every phone runs a HyperDHT server on its own key pair and only lets in the
// keys of its friends (and, while an invite is open, one stranger that shows
// the invite token). Between two friends exactly one side dials: the one with
// the lower public key. The other side waits for it. That way there is never
// more than one connection per pair, and nobody needs to sort out duplicates.
//
// Pairing (the first frame on a connection from an unknown phone):
//   guest -> host  { type: 'pair', token, name }
//   host -> guest  { type: 'paired', name }  or  { type: 'error', error }
// The host is the phone that showed the invite code, the guest scanned it.
// Both now know each other and share with each other by default.
//
// After that, on every connection, in both directions:
//   { type: 'hello', name, sharing }   its name, and whether it shares with you
//   { type: 'name', name }             it was renamed
//   { type: 'sharing', on }            it started or stopped sharing with you.
//                                      on: false means: forget my location.
//   { type: 'loc', lat, lon, acc, at, alt?, speed?, bearing?, battery? }
//                                      where it is. at: when the fix was taken
//   { type: 'locate' }                 "where are you now?": asks for a fresh fix
//   { type: 'ping', id, at }           "hey, look at me": a nudge for a notification.
//                                      Kept and resent until acked, for an hour
//   { type: 'ack', id }                got that ping
//   { type: 'unpaired' }               it removed you; remove it too
import b4a from 'b4a'
import z32 from 'z32'

export const INVITE_PREFIX = 'pearpin1'

export function encodeInvite (publicKey, token) {
  return `${INVITE_PREFIX}:${z32.encode(publicKey)}:${b4a.toString(token, 'hex')}`
}

export function decodeInvite (code) {
  const parts = String(code).trim().split(':')
  if (parts.length !== 3 || parts[0] !== INVITE_PREFIX) {
    throw new Error('Not a pearpin invite code')
  }

  let publicKey, token
  try {
    publicKey = z32.decode(parts[1])
    token = b4a.from(parts[2], 'hex')
  } catch {
    throw new Error('Damaged invite code')
  }
  if (publicKey.byteLength !== 32 || token.byteLength !== 16) {
    throw new Error('Damaged invite code')
  }

  return { publicKey, token }
}

// A location fix from the app or from the wire, or null if it is not one.
// Only known fields with sane values get through.
export function cleanFix (fix) {
  if (!fix || typeof fix !== 'object') return null

  const lat = num(fix.lat)
  const lon = num(fix.lon)
  const at = num(fix.at)
  if (lat === null || lon === null || at === null) return null
  if (lat < -90 || lat > 90 || lon < -180 || lon > 180 || at <= 0) return null

  const out = { lat, lon, acc: clamp(num(fix.acc), 0, 100_000) ?? 0, at: Math.round(at) }
  const alt = num(fix.alt)
  const speed = clamp(num(fix.speed), 0, 1_000)
  const bearing = clamp(num(fix.bearing), 0, 360)
  const battery = clamp(num(fix.battery), 0, 100)
  if (alt !== null) out.alt = alt
  if (speed !== null) out.speed = speed
  if (bearing !== null) out.bearing = bearing
  if (battery !== null) out.battery = Math.round(battery)
  return out
}

export function cleanName (name) {
  return typeof name === 'string' ? name.trim().slice(0, 64) : ''
}

export function toHex (buf) {
  return b4a.toString(buf, 'hex')
}

export function fromHex (str) {
  return b4a.from(str, 'hex')
}

// Resolves when a NoiseSecretStream from hyperdht is open, rejects on failure.
export async function opened (conn) {
  let error = null
  const onerror = (err) => { error = err }
  conn.on('error', onerror)

  const ok = await conn.opened
  conn.off('error', onerror)

  if (!ok) throw error || new Error('Connection failed')
}

function num (v) {
  return typeof v === 'number' && Number.isFinite(v) ? v : null
}

function clamp (v, min, max) {
  return v === null ? null : Math.min(Math.max(v, min), max)
}
