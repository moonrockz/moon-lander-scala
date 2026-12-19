import { test as base, expect } from '@playwright/test'

// The transport test intentionally requests missing, denied and redirected documents.
// Only allow the browser diagnostics for those exact routes, never application output.
function expectedNetworkError(message, origin) {
  const url = message.location().url
  const text = message.text()
  if (url === origin + '/denied/acme.toml')
    return /^Failed to load resource: .*status of 403 /.test(text)
  if (url === origin + '/missing/acme.toml')
    return /^Failed to load resource: .*status of 404 /.test(text)
  if (url === origin + '/acme.toml') return text === 'Failed to load resource: net::ERR_FAILED'
  const redirect = origin + '/redirect/acme.toml'
  return [
    'Not allowed to follow a redirection while loading ' + redirect,
    'Fetch API cannot load ' + redirect + ' due to access control checks.',
    'Failed to load resource: Not allowed to follow a redirection while loading ' + redirect,
  ].includes(text)
}

export const test = base.extend({
  pageErrors: [
    async ({ page, baseURL }, use, info) => {
      const errors = []
      page.on('pageerror', (error) => errors.push(error.message))
      page.on('console', (message) => {
        if (message.type() !== 'error') return
        if (info.title.startsWith('Transport ') && expectedNetworkError(message, baseURL)) return
        // The console test also compares every observed argument and event in order.
        if (
          info.title.startsWith('Console ') &&
          /^\d{4}-\d\d-\d\dT[\d:.]+Z (?:\[ERR\] failure\n    first\n    second|\[CRT\] stop)$/.test(
            message.text(),
          )
        )
          return
        errors.push(message.text())
      })
      await use()
      expect(errors, 'unexpected browser errors').toEqual([])
    },
    { auto: true },
  ],
})
export { expect }
