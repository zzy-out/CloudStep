import { locale, t } from './locale'
import { computed, ref, shallowRef } from 'vue'

export type Row = Record<string, any>
type User = { id: number; role: 'ADMIN' | 'TEACHER' | 'STUDENT'; username: string; display_name?: string }
export const me = ref<User>()
export const teacher = computed(() => me.value?.role === 'TEACHER')
export const admin = computed(() => me.value?.role === 'ADMIN')
export const student = computed(() => me.value?.role === 'STUDENT')
export const roleNames = computed(() => ({ ADMIN: t('管理员'), TEACHER: t('教师'), STUDENT: t('学生') }))
export const name = computed(() => me.value?.display_name || me.value?.username)
sessionStorage.removeItem('lms-token')
let sessionVersion = 0
export const sessionEpoch = () => sessionVersion
export function sessionChanged() {
  sessionVersion++
}
export const notice = ref('')
let timer: number
export function notify(message: string) {
  notice.value = message
  clearTimeout(timer)
  timer = window.setTimeout(() => (notice.value = ''), 4500)
}
export class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
  ) {
    super(message)
  }
}
export function clearSession() {
  sessionChanged()
  sessionStorage.removeItem('day')
  room.value = undefined
  me.value = undefined
  data.value = {}
  location.hash = ''
}
async function request(path: string, method: string, body?: unknown) {
  const headers = new Headers()
  const key = sessionEpoch()
  headers.set('X-LMS-Browser', '1')
  const form = body instanceof FormData
  if (body && !form) headers.set('Content-Type', 'application/json')
  const response = await fetch('/api' + path, {
    method,
    headers,
    body: form ? body : JSON.stringify(body),
    signal: AbortSignal.timeout(60000),
  }).catch(() => {
    throw new ApiError(0, t('连接失败，请检查网络后重试'))
  })
  if (response.ok) return response
  const code = response.status
  const info = await response.json().catch(() => ({}))
  if (code === 401 && path !== '/login' && key === sessionEpoch()) clearSession()
  const messages: Record<number, string> = {
    400: t('请检查输入内容和时间范围'),
    401: path === '/login' ? t('账号或密码错误') : t('登录已失效，请重新登录'),
    403: t('没有操作权限或课堂连接已失效'),
    404: t('记录不存在或已删除'),
    409: t('状态已变化或记录重复，请刷新后重试'),
    429: t('请求过多，请稍后重试'),
    410: t('课堂已结束'),
    413: t('文件过大，单个文件最多 25 MB'),
    503: t('课堂服务暂时不可用'),
  }
  const conflict = info.conflicts
    ?.map((c: Row) =>
      c.starts
        ? date(c.starts)
        : ({ lesson: t('课次'), exam: t('考试'), homework: t('作业') } as Row)[c.kind] + ' #' + c.id,
    )
    .join(locale.value === 'en-US' ? ', ' : '、')
  throw new ApiError(
    code,
    conflict
      ? t('存在冲突或未结束的安排：') + conflict
      : messages[code] || t('服务暂时不可用，请稍后重试'),
  )
}
export async function api<T = Row>(path: string, method = 'GET', body?: unknown): Promise<T> {
  const res = await request(path, method, body)
  const text = await res.text()
  return (text ? JSON.parse(text) : undefined) as T
}
export async function download(file: Row, preview = false) {
  const win = preview ? window.open('about:blank', '_blank') : null
  try {
    const res = await request('/files/' + file.id + '?preview=' + preview, 'GET')
    const blob = await res.blob()
    const url = URL.createObjectURL(blob)
    if (win && ['image/png', 'image/jpeg', 'application/pdf'].includes(blob.type)) {
      win.opener = null
      win.location.replace(url)
    } else {
      win?.close()
      const a = document.createElement('a')
      a.download = file.filename
      a.href = url
      a.click()
    }
    setTimeout(() => URL.revokeObjectURL(url), 120000)
  } catch (e) {
    win?.close()
    report(e)
  }
}
export function report(e: unknown) {
  notify(e instanceof Error ? e.message : t('操作未完成'))
}
export function date(value: string) {
  return value
    ? new Date(value).toLocaleString(locale.value, {
        month: '2-digit',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit',
        hour12: false,
      })
    : '—'
}
export function local(value: string | number = Date.now()) {
  const d = new Date(value)
  return new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().slice(0, 16)
}
export const iso = (value: string) => new Date(value).toISOString()
export const data = shallowRef<Record<string, Row[]>>({})
export const courses = computed(() =>
  Array.from(new Map((data.value.courses || []).map((c) => [c.id, c])).values()),
)
export const activeCourses = computed(() => courses.value.filter((c) => !c.archived))
export const label = (list: string, id: number) => {
  const item = data.value[list]?.find((r) => r.id === id)
  return item?.title || item?.name || item?.display_name || item?.username || '#' + id
}
export const loading = ref(false)
let loadId = 0
export async function refresh() {
  if (!me.value) return
  const current = ++loadId
  const key = sessionEpoch()
  loading.value = true
  try {
    const keys = [
      'classes',
      'courses',
      'schedule',
      ...(admin.value ? ['users'] : []),
      ...(!admin.value ? ['lessons', 'homework', 'exams'] : []),
    ]
    const result = await Promise.all(keys.map((k) => api<Row[]>('/' + k)))
    if (sessionEpoch() === key && current === loadId)
      data.value = Object.fromEntries(keys.map((k, i) => [k, result[i]]))
  } catch (e) {
    report(e)
  } finally {
    if (current === loadId) loading.value = false
  }
}
export const statuses: Row = computed(() => ({
  PLANNED: t('未开始'),
  LIVE: t('上课中'),
  ENDED: t('已结束'),
  CANCELLED: t('已取消'),
  OPEN: t('进行中'),
  ABSENT: t('未参加'),
  STARTED: t('答题中'),
  SUBMITTED: t('已交卷'),
  SCHEDULED: t('未开始'),
  GRADING: t('评分中'),
  NOT_STARTED: t('未开始'),
  GRADED: t('已批改'),
  MISSING: t('未提交'),
  PENDING: t('待批改'),
}))
export const page = ref(location.hash.slice(1) || 'home')
export function go(key: string) {
  location.hash = key
}
window.addEventListener('hashchange', () => {
  page.value = location.hash.slice(1) || 'home'
})
export const room = ref<Row>()
