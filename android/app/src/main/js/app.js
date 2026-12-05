/* global Bare, BareKit */
// Entry point of the Bare worklet inside the Android app. It runs the shared
// pearpin core and talks to the Kotlin side over Bare Kit IPC with
// newline-delimited JSON.
//
// Kotlin -> worklet: init, invite, cancel-invite, pair, location, share, pause,
//                    locate, locate-all, ping, unpair, rename
// worklet -> Kotlin: ready, state, invite, paired, pair-error, locate, ping,
//                    pinged, removed, error
import fs from 'bare-fs'
import path from 'bare-path'
import DHT from 'hyperdht'
import { Pearpin } from '../../../../../shared/pearpin.js'
import { onJSON, writeJSON } from '../../../../../shared/lines.js'

let ipc = null
let pin = null

// A thrown error would take the whole app down, so report it instead.
Bare.on('uncaughtException', (err) => report(err))
Bare.on('unhandledRejection', (err) => report(err))

waitForIPC().then((stream) => {
  ipc = stream
  onJSON(ipc, (cmd) => {
    oncommand(cmd).catch(report)
  })
})

async function oncommand (cmd) {
  if (cmd.type === 'init') return init(cmd)
  if (!pin) return

  switch (cmd.type) {
    case 'invite': return pin.invite()
    case 'cancel-invite': return pin.cancelInvite()
    case 'pair':
      try {
        await pin.pair(cmd.code, cmd.name)
      } catch (err) {
        send({ type: 'pair-error', error: err.message })
      }
      return
    case 'location': return pin.setLocation(cmd.fix)
    case 'share': return pin.share(cmd.publicKey, cmd.on === true)
    case 'pause': return pin.pause(cmd.on === true)
    case 'locate': return pin.locate(cmd.publicKey)
    case 'locate-all': return pin.locateAll()
    case 'ping': return pin.ping(cmd.publicKey)
    case 'unpair': return pin.unpair(cmd.publicKey)
    case 'rename': return pin.setName(cmd.name)
  }
}

async function init ({ dir, name }) {
  if (pin) {
    pin.setName(name)
    send({ type: 'ready', publicKey: pin.key, ...pin.snapshot() })
    return
  }

  const file = path.join(dir, 'state.json')
  let state = {}
  try {
    state = JSON.parse(fs.readFileSync(file, 'utf8'))
  } catch {}

  pin = new Pearpin({
    dht: new DHT(),
    name,
    state,
    save (s) {
      fs.writeFileSync(file + '.tmp', JSON.stringify(s))
      fs.renameSync(file + '.tmp', file)
    },
    emit: send
  })

  await pin.start()
}

function send (event) {
  if (ipc) writeJSON(ipc, event)
}

function report (err) {
  console.error(err)
  send({ type: 'error', error: String((err && err.stack) || err) })
}

function waitForIPC () {
  return new Promise((resolve) => {
    if (BareKit.IPC) return resolve(BareKit.IPC)
    const timer = setInterval(() => {
      if (!BareKit.IPC) return
      clearInterval(timer)
      resolve(BareKit.IPC)
    }, 10)
  })
}
