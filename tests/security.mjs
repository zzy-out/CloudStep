import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'

const base = 'http://127.0.0.1:' + (process.env.LMS_PORT || 8080) + '/api'
const browser = { 'X-LMS-Browser': '1' }
async function call(path, { method = 'GET', headers = {}, body, status = 200 } = {}) {
  const response = await fetch(base + path, {
    method, headers: { 'Content-Type': 'application/json', ...headers },
    body: JSON.stringify(body),
  })
  assert.equal(response.status, status, path)
  return response
}
const login = await call('/login', { method: 'POST', headers: browser,
  body: { username: 'admin', password: process.env.LMS_ADMIN_PASSWORD } })
const header = login.headers.get('set-cookie')
assert.match(header, /HttpOnly/i)
assert.match(header, /SameSite=Strict/i)
assert.ok(!(await login.json()).token)
const cookie = { Cookie: header.split(';')[0] }
await call('/me', { headers: cookie })
await call('/logout', { method: 'POST', headers: cookie, status: 403 })
const username = randomBytes(8).toString('hex')
const password = randomBytes(12).toString('hex')
await call('/users', { method: 'POST', headers: { ...browser, ...cookie },
  body: { username, password, role: 'TEACHER' } })
const teacher = await (await call('/login', { method: 'POST', body: { username, password } })).json()
const headers = { Authorization: 'Bearer ' + teacher.token }
await call('/users', { headers, status: 403 })
await call('/classes/1/students/1', { method: 'PUT', headers, status: 403 })
const unknown = randomBytes(8).toString('hex')
for (let i = 0; i < 11; i++) {
  await call('/login', { method: 'POST', body: { username: unknown, password },
    status: i < 10 ? 401 : 429 })
}
await call('/logout', { method: 'POST', headers: { ...browser, ...cookie } })
await call('/me', { headers: cookie, status: 401 })
console.log('PASS cookie, CSRF, roster scope, rate limit and logout')
