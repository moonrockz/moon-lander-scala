// The official SignalR JavaScript client of the compatibility suite, for Node.js and Bun.
// Usage: client.mjs <signalr-10|signalr-11> <hub URL> <short hub URL> <peer> <run key> <scenario>...
// It writes "pass <scenario>" or "fail <scenario>: <reason>" for each scenario.
const [library, hubUrl, , , , ...scenarios] = process.argv.slice(2)
if (!library || !hubUrl) {
  console.error('Usage: client.mjs <library> <hub URL> <short hub URL> <peer> <run key> <scenario>...')
  process.exit(2)
}
const loaded = await import(library)
const signalR = loaded.default ?? loaded

const connect = async () => {
  const connection = new signalR.HubConnectionBuilder()
    .withUrl(hubUrl)
    .configureLogging(signalR.LogLevel.None)
    .build()
  await connection.start()
  return connection
}

const expect = (holds, detail) => {
  if (!holds) throw new Error(detail)
}

const run = {
  invoke: async () => {
    const connection = await connect()
    try {
      const sum = await connection.invoke('add', 2, 3)
      expect(sum === 5, `add(2, 3) gave ${sum}`)
    } finally {
      await connection.stop()
    }
  },
}

let failed = false
for (const scenario of scenarios) {
  let timer
  try {
    const work = run[scenario]
    if (!work) throw new Error('the scenario is not known to this client')
    const limit = new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error('no result within 15 seconds')), 15000)
    })
    await Promise.race([work(), limit])
    console.log(`pass ${scenario}`)
  } catch (error) {
    failed = true
    const reason = String((error && error.message) || error).replace(/[\r\n]+/g, ' ')
    console.log(`fail ${scenario}: ${reason}`)
  } finally {
    clearTimeout(timer)
  }
}
// The exit code is set, and the program ends by itself when its connections are closed.
process.exitCode = failed ? 1 : 0
