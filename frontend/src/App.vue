<script setup lang="ts">
import { computed, defineAsyncComponent, onMounted, onUnmounted, ref, watch } from 'vue'
import {
  ArrowRight,
  CalendarDays,
  ChevronRight,
  CircleUserRound,
  Eye,
  EyeOff,
  BookOpen,
  GraduationCap,
  LayoutGrid,
  LockKeyhole,
  LogOut,
  Menu,
  NotebookPen,
  ClipboardList,
  RefreshCw,
  UsersRound,
  UserRound,
  LibraryBig,
  Contact,
  X,
  Video,
  FileCheck2,
  Clock3,
} from 'lucide-vue-next'
import {
  me,
  roleNames,
  name,
  api,
  sessionEpoch,
  sessionChanged,
  clearSession,
  data,
  refresh,
  loading,
  teacher,
  student,
  admin,
  go,
  page,
  notify,
  notice,
  report,
  room,
  courses,
  label,
  local,
  type Row,
} from './api'
import Landscape from './Landscape.vue'
import Teaching from './Teaching.vue'
import Tasks from './Tasks.vue'
import Exams from './Exams.vue'
const language = ref(localStorage.getItem('cloudstep-language') || 'zh')
function switchLanguage() {
  language.value = language.value === 'zh' ? 'en' : 'zh'
  localStorage.setItem('cloudstep-language', language.value)
}
const Live = defineAsyncComponent(() => import('./Live.vue'))
const username = ref(''),
  password = ref(''),
  show = ref(false),
  busy = ref(false),
  ready = ref(false)
const error = ref(''),
  drawer = ref(false)
const links = computed(() => [
  { id: 'home', title: language.value === 'en' ? 'Home' : '首页', icon: LayoutGrid },
  { id: 'schedule', title: language.value === 'en' ? 'Schedule' : '课程表', icon: CalendarDays },
  { id: 'courses', title: student.value ? '我的课程' : '课程管理', icon: BookOpen },
  ...(!student.value ? [{ id: 'classes', title: '班级管理', icon: UsersRound }] : []),
  ...(admin.value
    ? [{ id: 'users', title: '账号管理', icon: Contact }]
    : [
        { id: 'lessons', title: '课堂与考勤', icon: Video },
        { id: 'homework', title: student.value ? '我的作业' : '作业管理', icon: NotebookPen },
        ...(teacher.value ? [{ id: 'papers', title: '题库与试卷', icon: LibraryBig }] : []),
        { id: 'exams', title: teacher.value ? '考试管理' : '在线考试', icon: ClipboardList },
      ]),
  { id: 'profile', title: '个人中心', icon: CircleUserRound },
])
const current = computed(() => links.value.find((l) => l.id === page.value) || links.value[0])
watch(page, () => {
  drawer.value = false
  window.scrollTo(0, 0)
})
const today = ref(local().slice(0, 10))
async function syncSchedule() {
  today.value = local().slice(0, 10)
  if (
    !me.value ||
    admin.value ||
    room.value ||
    document.hidden ||
    loading.value ||
    !['home', 'schedule', 'lessons'].includes(current.value.id)
  )
    return
  const key = sessionEpoch()
  try {
    const [schedule, lessons] = await Promise.all([api<Row[]>('/schedule'), api<Row[]>('/lessons')])
    if (key === sessionEpoch() && !room.value && data.value.classes)
      data.value = { ...data.value, schedule, lessons }
  } catch (e) {
    if (e instanceof Error && !me.value) report(e)
  }
}
const poll = window.setInterval(syncSchedule, 15000)
document.addEventListener('visibilitychange', syncSchedule)
onUnmounted(() => {
  clearInterval(poll)
  document.removeEventListener('visibilitychange', syncSchedule)
})
watch(page, syncSchedule)
const upcoming = computed(
  () =>
    data.value.schedule?.filter(
      (r) => local(r.starts).startsWith(today.value) && r.status !== 'CANCELLED',
    ) || [],
)
const live = computed(() => data.value.lessons?.filter((l) => !l.ended) || [])
const metrics = computed(() => [
  {
    id: 'courses',
    icon: BookOpen,
    title: student.value ? '我的课程' : '课程总数',
    total: courses.value.length,
  },
  { id: 'schedule', icon: CalendarDays, title: '今日课次', total: upcoming.value.length },
  ...(admin.value
    ? [{ id: 'users', icon: UsersRound, title: '账号总数', total: data.value.users?.length }]
    : [
        {
          id: 'homework',
          icon: NotebookPen,
          title: student.value ? '待交作业' : '已布置作业',
          total: data.value.homework?.filter(
            (h) => !student.value || (!h.revision && new Date(h.deadline).getTime() > Date.now()),
          ).length,
        },
        {
          id: 'exams',
          icon: FileCheck2,
          title: student.value ? '待考场次' : '已发布考试',
          total: data.value.exams?.filter(
            (e) => !student.value || ['OPEN', 'STARTED', 'SCHEDULED'].includes(e.status),
          ).length,
        },
      ]),
])
async function restore() {
  me.value = await api('/me')
  await refresh()
}
onMounted(async () => {
  try {
    await restore()
  } catch (e) {
    if (me.value) report(e)
  } finally {
    ready.value = true
  }
})
async function login() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await api('/login', 'POST', {
      username: username.value.trim(),
      password: password.value,
    })
    sessionChanged()
    password.value = ''
    await restore()
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
async function logout() {
  try {
    await api('/logout', 'POST')
  } catch {
    notify('已退出本机登录')
  } finally {
    clearSession()
    username.value = ''
  }
}
async function enter(row: Row) {
  try {
    if (!row.lesson_id) row.lesson_id = (await api('/schedule/' + row.id + '/start', 'POST')).id
    room.value = { id: row.lesson_id, title: row.title }
  } catch (e) {
    report(e)
  }
}
function closeRoom() {
  room.value = undefined
  refresh()
}
</script>

<template>
  <div v-if="notice" class="toast" role="status">
    {{ notice }}<button @click="notice = ''"><X :size="17" /></button>
  </div>
  <template v-if="ready">
    <main v-if="!me" class="login">
      <aside class="cover">
        <Landscape />
        <div class="brand">
          <span class="mark"><GraduationCap /></span><span class="brand-name">CloudStep<small>云阶课堂</small></span>
        </div>
        <div class="caption">
          <p>在线学习平台</p>
          <h1>山海之间，课堂相见。</h1>
        </div>
      </aside>
      <section class="login-body">
        <form @submit.prevent="login" class="auth">
        <button type="button" class="language-switch" @click="switchLanguage">{{ language === 'zh' ? 'English' : '中文' }}</button>
          <div class="brand">
            <span class="mark"><GraduationCap /></span><span class="brand-name">CloudStep<small>云阶课堂</small></span>
          </div>
          <h1>{{ language === 'en' ? 'Welcome back' : '欢迎回来' }}</h1>
          <p>{{ language === 'en' ? 'Sign in with your school or organization account' : '使用学校或机构提供的账号登录' }}</p>
          <label for="username">{{ language === 'en' ? 'Username' : '账号' }}</label>
          <div class="input">
            <UserRound /><input
              id="username"
              required
              :placeholder="language === 'en' ? 'Enter your username' : '请输入账号'"
              v-model="username"
              autocomplete="username"
            />
          </div>
          <label for="password">{{ language === 'en' ? 'Password' : '密码' }}</label>
          <div class="input">
            <LockKeyhole /><input
              id="password"
              required
              v-model="password"
              :type="show ? 'text' : 'password'"
              :placeholder="language === 'en' ? 'Enter your password' : '请输入密码'"
              autocomplete="current-password"
            />
            <button
              type="button"
              class="icon"
              :aria-label="show ? '隐藏密码' : '显示密码'"
              @click="show = !show"
            >
              <EyeOff v-if="show" /><Eye v-else />
            </button>
          </div>
          <p role="alert" class="error" v-if="error">{{ error }}</p>
          <button class="primary login-btn" :disabled="busy">
            {{ busy ? (language === 'en' ? 'Signing in…' : '正在登录…') : (language === 'en' ? 'Sign in' : '登录') }}<ArrowRight />
          </button>
          <p class="help">{{ language === 'en' ? 'Forgot your password? Contact your administrator.' : '忘记密码？请联系管理员重置' }}</p>
        </form>
      </section>
    </main>
    <Live v-else-if="room" :lesson="room" @exit="closeRoom" />
    <div v-else class="layout">
      <div v-if="drawer" class="shade" @click="drawer = false"></div>
      <aside class="sidebar" :class="{ open: drawer }">
        <div class="brand">
          <span class="mark"><GraduationCap /></span><span class="brand-name">CloudStep<small>云阶课堂</small></span>
        </div>
        <nav>
          <a
            v-for="l in links"
            :key="l.id"
            :href="'#' + l.id"
            :class="{ current: current.id === l.id }"
            @click="drawer = false"
            ><component :is="l.icon" />{{ l.title }}</a
          >
        </nav>
        <button class="logout" @click="logout"><LogOut />退出登录</button>
      </aside>
      <div class="workspace">
        <header class="top">
        <button type="button" @click="switchLanguage">{{ language === 'zh' ? 'English' : '中文' }}</button>
          <button class="mobile icon" aria-label="菜单" @click="drawer = true"><Menu /></button>
          <strong>{{ current.title }}</strong>
          <div class="spacer"></div>
          <button class="icon" aria-label="刷新" @click="refresh" :disabled="loading">
            <RefreshCw :class="{ spin: loading }" />
          </button>
          <button class="identity" @click="go('profile')">
            <span class="avatar">{{ name?.slice(0, 1) }}</span
            >{{ name }}<small>{{ roleNames[me.role] }}</small>
          </button>
        </header>
        <main class="content" v-if="data.classes">
          <template v-if="current.id === 'home'">
            <section class="welcome">
              <Landscape />
              <div>
                <p>
                  {{
                    new Date().toLocaleDateString('zh-CN', {
                      month: 'long',
                      day: 'numeric',
                      weekday: 'long',
                    })
                  }}
                </p>
                <h1>你好，{{ name }}</h1>
                <button @click="go('schedule')">查看课程表<ArrowRight /></button>
              </div>
            </section>
            <section class="metrics">
              <button v-for="m in metrics" :key="m.id" @click="go(m.id)" class="panel">
                <span><component :is="m.icon" /></span>
                <div>
                  <p>{{ m.title }}</p>
                  <b>{{ m.total }}</b>
                </div>
                <ChevronRight class="push" />
              </button>
            </section>
            <div class="columns">
              <section class="panel">
                <div class="section-head">
                  <h2>今日课程</h2>
                  <button class="link" @click="go('schedule')">全部课表<ChevronRight /></button>
                </div>
                <div v-for="r in upcoming" :key="r.id" class="row">
                  <strong>{{ local(r.starts).slice(-5) }}</strong>
                  <div>
                    <b>{{ r.title }}</b>
                    <p>{{ r.class_name }} · {{ r.username }}</p>
                  </div>
                  <button
                    v-if="!admin && (r.status === 'LIVE' || (teacher && r.status === 'PLANNED'))"
                    class="primary push"
                    @click="enter(r)"
                  >
                    {{ r.lesson_id ? '进入课堂' : '开始课堂' }}
                  </button>
                  <small v-else class="push">{{
                    r.status === 'ENDED' ? '已结束' : r.status === 'LIVE' ? '上课中' : '未开始'
                  }}</small>
                </div>
                <div class="empty" v-if="!upcoming.length"><CalendarDays />今天没有安排课程</div>
              </section>
              <section class="panel">
                <h2>{{ admin ? '管理入口' : '正在上课' }}</h2>
                <template v-if="admin"
                  ><button v-for="l in links.slice(2, -1)" :key="l.id" class="row wide" @click="go(l.id)">
                    <component :is="l.icon" />{{ l.title }}<ChevronRight class="push" /></button
                ></template>
                <template v-else>
                  <button
                    class="row wide"
                    v-for="l in live"
                    :key="l.id"
                    @click="room = { id: l.id, title: label('classes', l.class_id) }"
                  >
                    <Video />{{ label('classes', l.class_id) }}<ChevronRight class="push" />
                  </button>
                  <div v-if="!live.length" class="empty"><Clock3 />暂无进行中的课堂</div>
                </template>
              </section>
            </div>
          </template>
          <section v-else-if="current.id === 'profile'" class="panel">
            <h2>个人资料</h2>
            <div class="row">
              <span class="avatar">{{ name?.slice(0, 1) }}</span
              ><b>{{ name }}</b
              >{{ roleNames[me.role] }}
            </div>
            <div class="row">账号　{{ me.username }}</div>
            <button @click="logout" class="outline">退出登录</button>
          </section>
          <Tasks v-else-if="current.id === 'homework'" />
          <Exams v-else-if="['exams', 'papers'].includes(current.id)" :key="current.id" />
          <Teaching v-else :key="current.id" :section="current.id" />
        </main>
        <div class="empty" v-else>{{ loading ? '正在加载…' : '数据加载失败，请刷新' }}</div>
      </div>
    </div>
  </template>
</template>
