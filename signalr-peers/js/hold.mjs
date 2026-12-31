// The holding client of the signal leg of the compatibility suite: the official SignalR
// JavaScript client in Node.js, with automatic reconnect.
//
// Usage: hold.mjs <signalr-11> <hub URL>. It writes `package <version>` for the package that it
// loaded, and `pass signal-connected` when an invocation completed. Then it waits for the stop of
// its server and says how it learned of it: `pass signal-reconnect-after-close` when it starts to
// reconnect after a close with no error, which is a Close message that allows a reconnect, and
// `pass signal-reconnect-after-loss` when it starts to reconnect after an error of its connection.
// It fails when the connection closes and no reconnect begins.
const [library, hub] = process.argv.slice(2)
if (!library || !hub) {
  console.error('Usage: hold.mjs <library> <hub URL>')
  process.exit(2)
}
const loaded = await import(library)
const signalR = loaded.default ?? loaded
// The runner compares the major version with the one that the signal leg names.
console.log(`package ${signalR.VERSION}`)

const afterClose = 'signal-reconnect-after-close'
const afterLoss = 'signal-reconnect-after-loss'
const oneLine = (text) => String(text).replace(/[\r\n]+/g, ' ')

const connection = new signalR.HubConnectionBuilder()
  .withUrl(hub)
  // One late retry: the client says that it reconnects, and ends long before it connects again.
  .withAutomaticReconnect([60000])
  .configureLogging(signalR.LogLevel.None)
  .build()

let reconnecting = false
connection.onreconnecting((error) => {
  reconnecting = true
  console.log(`pass ${error ? afterLoss : afterClose}`)
  // A stop in this handler ends the reconnect, and the client raises no close event after it.
  connection.stop().finally(() => process.exit(0))
})
connection.onclose((error) => {
  if (reconnecting) return
  const reason = oneLine(`the connection closed and no reconnect began: ${error?.message ?? 'no error'}`)
  console.log(`fail ${afterClose}: ${reason}`)
  console.log(`fail ${afterLoss}: ${reason}`)
  process.exit(1)
})

try {
  await connection.start()
  const sum = await connection.invoke('add', 1, 1)
  if (sum !== 2) throw new Error(`add gave ${sum}`)
  console.log('pass signal-connected')
} catch (error) {
  console.log(`fail signal-connected: ${oneLine(error?.message ?? error)}`)
  process.exit(1)
}
