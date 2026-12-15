// Injected first in <head> by the app. The game asks the server for its scene
// blocks with an encrypted POST. The app already holds those blocks on the
// device (decrypted once, at download time), so this answers the same request
// locally: it wraps the block for the page's own one-time key exactly as the
// server does, and the game's code opens it without knowing the difference.
(() => {
  if (window.__swingOffline) return
  window.__swingOffline = true
  const real = window.fetch.bind(window)
  const scene = /^\/scene\/[0-9a-f]{16}-\d+$/
  const curve = { name: 'ECDH', namedCurve: 'P-256' }
  const aes = { name: 'AES-GCM', length: 256 }
  window.fetch = async function (input, init) {
    let url
    try {
      url = new URL(typeof input === 'string' ? input : (input && input.url) || String(input), location.href)
    } catch (e) {
      return real(input, init)
    }
    if (init && init.method === 'POST' && url.origin === location.origin && scene.test(url.pathname)) {
      try {
        const body = init.body
        const peerBytes = body instanceof ArrayBuffer ? body
          : body.buffer.slice(body.byteOffset, body.byteOffset + body.byteLength)
        const local = await real('/__local' + url.pathname, { cache: 'no-store' })
        if (!local.ok) return new Response(null, { status: 404 })
        const plain = await local.arrayBuffer()
        const pair = await crypto.subtle.generateKey(curve, false, ['deriveKey'])
        const pub = await crypto.subtle.exportKey('raw', pair.publicKey)
        const peer = await crypto.subtle.importKey('raw', peerBytes, curve, false, [])
        const key = await crypto.subtle.deriveKey({ name: 'ECDH', public: peer }, pair.privateKey, aes, false, ['encrypt'])
        const iv = crypto.getRandomValues(new Uint8Array(12))
        const sealed = await crypto.subtle.encrypt(
          { name: 'AES-GCM', iv, additionalData: new TextEncoder().encode(url.pathname) }, key, plain)
        const out = new Uint8Array(77 + sealed.byteLength)
        out.set(new Uint8Array(pub), 0)
        out.set(iv, 65)
        out.set(new Uint8Array(sealed), 77)
        return new Response(out, { status: 200, headers: { 'Content-Type': 'application/octet-stream' } })
      } catch (e) {
        return new Response(null, { status: 500 })
      }
    }
    return real(input, init)
  }
})()
