// A passing subset cannot qualify the entire browser slice.
export const cases = [
  'WEB-1',
  'Acme',
  'Transport',
  'Cleanup',
  'Disconnect',
  'Workspace',
  'Profiles',
  'Replay',
  'Persistence',
  'Serialization',
  'Ownership',
  'Console',
  'Rendering',
]
export function complete(engines, results) {
  return (
    engines.length > 0 &&
    engines.every((engine) =>
      cases.every((id) =>
        results.some((row) => row.engine === engine && row.id === id && row.status === 'passed'),
      ),
    ) &&
    results.every((row) => row.status === 'passed')
  )
}

export default class Qualification {
  results = []
  onTestEnd(test, result) {
    this.results.push({
      engine: test.parent.project().name,
      id: test.title.split(' ')[0],
      status: result.status,
    })
  }
  onEnd(result) {
    const engines =
      process.env.BROWSER_GATE === 'full'
        ? ['chromium', 'firefox', 'webkit']
        : ['chromium', 'firefox']
    if (result.status !== 'passed' || !complete(engines, this.results)) {
      console.error('Incomplete browser qualification', engines, this.results)
      return { status: 'failed' }
    }
    for (const engine of engines)
      console.log(engine, this.results.filter((row) => row.engine === engine).length, 'passed')
  }
}
