// The official SignalR JavaScript client of the compatibility suite, for Node.js and Bun.
//
// Usage: client.mjs <signalr-10 | signalr-11> <hub URL> <URL of the hub with short timeouts>
// <server> <unique text> <scenario>... It writes `package <version>` for the package that it
// loaded, and then `pass <scenario>` or `fail <scenario>: <reason>` for each scenario. It fails
// when a scenario fails.
import assert from 'node:assert/strict'

const [library, hub, shortHub, , key, ...ids] = process.argv.slice(2)
if (!library || !hub || !shortHub || !key) {
  console.error('Usage: client.mjs <library> <hub URL> <short hub URL> <server> <unique text> <scenario>...')
  process.exit(2)
}
const loaded = await import(library)
const signalR = loaded.default ?? loaded
// The runner compares the major version with the one that the pair names.
console.log(`package ${signalR.VERSION}`)
const delay = (milliseconds) => new Promise((resolve) => setTimeout(resolve, milliseconds))

const build = (url, options = {}) =>
  new signalR.HubConnectionBuilder().withUrl(url, options).configureLogging(signalR.LogLevel.None)

const connect = async (user) => {
  const connection = build(hub, user ? { accessTokenFactory: () => user } : {}).build()
  await connection.start()
  return connection
}

const withConnection = async (body) => {
  const connection = await connect()
  try {
    await body(connection)
  } finally {
    await connection.stop()
  }
}

// Two connections of one user and one connection of another user.
const withThree = async (body) => {
  const members = []
  const open = async (user) => {
    const connection = await connect(`${user}-${key}`)
    const notes = []
    // The handler gives no value back: a value would be a client result that no server asked for.
    connection.on('note', (text) => {
      notes.push(text)
    })
    members.push({ connection, notes })
    // The connect handler of the server ran before this call.
    await connection.invoke('add', 0, 0)
  }
  try {
    await open('ana')
    await open('ana')
    await open('bob')
    await body(...members)
  } finally {
    for (const { connection } of members) await connection.stop()
  }
}

const expectNotes = async (...expected) => {
  for (let i = 0; i < 200 && expected.some(([m, notes]) => m.notes.length < notes.length); i++) {
    await delay(10)
  }
  // A note for the wrong connection has the time to arrive.
  await delay(100)
  for (const [member, notes] of expected) assert.deepEqual(member.notes, notes)
}

const expectSeen = async (connection, text) => {
  for (let i = 0; i < 200; i++) {
    if (await connection.invoke('wasSeen', text)) return
    await delay(10)
  }
  assert.fail(`the server did not see ${text}`)
}

const expectHubError = async (connection, method, ...args) => {
  await assert.rejects(connection.invoke(method, ...args), (error) => error.message.includes(method))
  // The connection stays open.
  assert.equal(await connection.invoke('add', 1, 1), 2)
}

// The end of a connection with automatic reconnect.
const ended = async (url, keepAlive, serverTimeout, body) => {
  const connection = build(url).withAutomaticReconnect([30000]).build()
  connection.keepAliveIntervalInMilliseconds = keepAlive
  connection.serverTimeoutInMilliseconds = serverTimeout
  const result = new Promise((resolve) => {
    connection.onreconnecting((error) => resolve({ reconnecting: true, error }))
    connection.onclose((error) => resolve({ reconnecting: false, error }))
  })
  await connection.start()
  await body(connection)
  const end = await result
  await connection.stop()
  return end
}

const sample = {
  userName: 'ana é 😀',
  priority: 2,
  data: Buffer.from([0x00, 0x01, 0xfe, 0xff]).toString('base64'),
  sentAt: '2026-12-01T10:15:00.1234567Z',
  total: Number.MAX_SAFE_INTEGER,
  grid: [[1, 2], [], [-3]],
}

const scenarios = {
  invoke: () =>
    withConnection(async (connection) => assert.equal(await connection.invoke('add', 2, 3), 5)),
  send: () =>
    withConnection(async (connection) => {
      await connection.send('log', `log-${key}`)
      await expectSeen(connection, `log-${key}`)
    }),
  'server-stream': () =>
    withConnection(async (connection) => {
      const items = []
      await new Promise((resolve, reject) =>
        connection.stream('counter', 200).subscribe({
          next: (item) => items.push(item),
          complete: resolve,
          error: reject,
        }),
      )
      assert.deepEqual(items, Array.from({ length: 200 }, (_, i) => i + 1))
    }),
  'upload-stream': () =>
    withConnection(async (connection) => {
      const subject = new signalR.Subject()
      const result = connection.invoke('sum', 5, subject)
      for (let n = 1; n <= 200; n++) subject.next(n)
      subject.complete()
      assert.equal(await result, 20105)
    }),
  'stream-cancel': () =>
    withConnection(async (connection) => {
      let items = 0
      await new Promise((resolve, reject) => {
        const subscription = connection.stream('endless', `stream-${key}`).subscribe({
          next: () => {
            if (++items === 3) {
              subscription.dispose()
              resolve()
            }
          },
          complete: () => {},
          error: reject,
        })
      })
      await expectSeen(connection, `stream-${key}`)
    }),
  others: () =>
    withThree(async (a, b, c) => {
      await a.connection.invoke('toOthers', 'hi')
      await expectNotes([a, []], [b, ['hi']], [c, ['hi']])
    }),
  group: () =>
    withThree(async (a, b, c) => {
      await a.connection.invoke('join', `group-${key}`)
      await b.connection.invoke('join', `group-${key}`)
      await c.connection.invoke('toGroup', `group-${key}`, 'hi')
      await expectNotes([a, ['hi']], [b, ['hi']], [c, []])
    }),
  'others-in-group': () =>
    withThree(async (a, b, c) => {
      await a.connection.invoke('join', `room-${key}`)
      await b.connection.invoke('join', `room-${key}`)
      await a.connection.invoke('toOthersInGroup', `room-${key}`, 'hi')
      await expectNotes([a, []], [b, ['hi']], [c, []])
    }),
  user: () =>
    withThree(async (a, b, c) => {
      await c.connection.invoke('toUser', `ana-${key}`, 'hi')
      await expectNotes([a, ['hi']], [b, ['hi']], [c, []])
    }),
  'client-result': () =>
    withConnection(async (connection) => {
      connection.on('confirm', () => true)
      assert.equal(await connection.invoke('ask'), true)
    }),
  'payload-round-trip': () =>
    withConnection(async (connection) =>
      assert.deepEqual(await connection.invoke('echo', sample), sample),
    ),
  'payload-from-server': () =>
    withConnection(async (connection) => {
      const received = new Promise((resolve) =>
        connection.on('receiveSample', (value) => {
          resolve(value)
        }),
      )
      await connection.invoke('sendSample', sample)
      assert.deepEqual(await received, sample)
    }),
  'invalid-arguments': () =>
    withConnection((connection) => expectHubError(connection, 'add', 'x', 1)),
  'unknown-method': () => withConnection((connection) => expectHubError(connection, 'missing')),
  fragments: () =>
    withConnection(async (connection) => {
      // A text of this size is more than one WebSocket frame for some servers.
      const text = 'ana é 😀 '.repeat(1000)
      assert.equal(await connection.invoke('echoText', text), text)
    }),
  'keep-alive-timeout': async () => {
    // The server sends no Ping, so the client ends the connection.
    const { error } = await ended(shortHub, 300, 1000, () => {})
    assert.match(error.message, /timeout/i)
  },
  'close-reconnect': async () => {
    // The client sends its Pings too late, so the server closes the connection and permits a
    // reconnect.
    const { reconnecting, error } = await ended(shortHub, 5000, 30000, () => {})
    assert.equal(reconnecting, true)
    assert.match(error.message, /Server returned an error on close/)
  },
  'server-stop': async () => {
    const { reconnecting, error } = await ended(hub, 15000, 30000, (connection) =>
      connection.send('shutdown'),
    )
    assert.equal(reconnecting, true)
    assert.equal(error, undefined)
  },
}

let failed = false
for (const id of ids) {
  let timer
  try {
    if (!Object.hasOwn(scenarios, id)) throw new Error('this client has no code for the scenario')
    const limit = new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error('no end in 15 seconds')), 15000)
    })
    await Promise.race([scenarios[id](), limit])
    console.log(`pass ${id}`)
  } catch (error) {
    failed = true
    console.log(`fail ${id}: ${String((error && error.message) || error).replace(/[\r\n]+/g, ' ')}`)
  } finally {
    clearTimeout(timer)
  }
}
process.exit(failed ? 1 : 0)
