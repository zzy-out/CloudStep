<script setup lang="ts">
import { t } from './locale'
import { computed, ref } from 'vue'
import {
  Plus,
  Download,
  Trash2,
  ChevronLeft,
  ChevronRight,
  CalendarDays,
  BookOpen,
  Video,
  Paperclip,
} from 'lucide-vue-next'
import {
  admin,
  student,
  teacher,
  me,
  api,
  data,
  refresh,
  local,
  date,
  iso,
  room,
  report,
  notify,
  label,
  download,
  roleNames,
  courses,
  activeCourses,
  statuses,
  type Row,
} from './api'
import Modal from './Modal.vue'
const props = defineProps<{ section: string }>()
const titles: Row = computed(() => ({
  schedule: t('课程安排'),
  users: t('账号'),
  classes: t('班级'),
  courses: t('课程'),
  lessons: t('课堂与考勤'),
}))
const day = ref(sessionStorage.getItem('day') || local().slice(0, 10)),
  query = ref('')
const rows = computed(() => {
  const items = props.section === 'courses' ? courses.value : data.value[props.section] || []
  return items.filter((r) =>
    props.section === 'schedule'
      ? !day.value || local(r.starts).slice(0, 10) === day.value
      : [r.title, r.name, r.display_name, r.username, r.class_id && label('classes', r.class_id)].some(
          (v) => v?.toString().includes(query.value),
        ),
  )
})
function shift(step: number) {
  const d = new Date((day.value || local().slice(0, 10)) + 'T12:00')
  d.setDate(d.getDate() + step)
  day.value = local(d.getTime()).slice(0, 10)
}
const modal = ref(''),
  form = ref<Row>({}),
  selected = ref<Row>({}),
  list = ref<Row[]>([]),
  busy = ref(false),
  file = ref<File>()
const staff = computed(() => data.value.users?.filter((u) => u.role === 'TEACHER') || [])
const offerings = (id: number) => data.value.courses.filter((c) => c.id === id && c.class_id)
function edit(row: Row = {}) {
  form.value = {
    ...row,
    name: row.display_name || row.name,
    teacher: row.teacher || (admin.value ? staff.value[0]?.id : me.value?.id),
    role: row.role || 'STUDENT',
    courseId: row.course_id,
    classId: row.class_id,
    starts: row.starts ? local(row.starts) : (day.value || local().slice(0, 10)) + 'T09:00',
    ends: row.ends ? local(row.ends) : (day.value || local().slice(0, 10)) + 'T10:00',
  }
  modal.value = 'edit'
}
async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  try {
    await action()
  } catch (e) {
    report(e)
  } finally {
    busy.value = false
  }
}
async function save() {
  await run(async () => {
    const f = form.value
    const payload: Row = {
      courses: { title: f.title, description: f.description, teacher: f.teacher },
      classes: { name: f.name, teacher: f.teacher },
      users: { username: f.username, name: f.name, role: f.role, password: f.password || undefined },
      schedule: { courseId: f.courseId, classId: f.classId, starts: iso(f.starts), ends: iso(f.ends) },
    }
    await api(
      '/' + props.section + (f.id ? '/' + f.id : ''),
      f.id ? 'PUT' : 'POST',
      payload[props.section],
    )
    if (props.section === 'schedule') day.value = f.starts.slice(0, 10)
    modal.value = ''
    notify(t('保存成功'))
    await refresh()
  })
}
function mutate(path: string, method: string, confirmText?: string) {
  if (confirmText && !confirm(confirmText)) return
  run(async () => {
    await api(path, method)
    await refresh()
    if (modal.value) await details(modal.value, selected.value)
  })
}
async function details(kind: string, row: Row) {
  try {
    let items: Row[] = []
    if (kind === 'roster') items = await api('/classes/' + row.id + '/students')
    if (kind === 'files') items = await api('/courses/' + row.id + '/files')
    if (kind === 'attendance') {
      const att = await api('/lessons/' + row.id + '/attendance')
      row = { ...row, att }
      items = att.rows || []
    }
    selected.value = row
    list.value = items
    form.value = {}
    file.value = undefined
    modal.value = kind
  } catch (e) {
    report(e)
  }
}
function addStudent() {
  run(async () => {
    await api('/classes/' + selected.value.id + '/students', 'POST', { username: form.value.student })
    await details('roster', selected.value)
  })
}
function upload() {
  run(async () => {
    if (!file.value) return
    const body = new FormData()
    body.append('file', file.value)
    body.append('title', form.value.title)
    await api('/courses/' + selected.value.id + '/files', 'POST', body)
    await details('files', selected.value)
    notify(t('课件已上传'))
  })
}
function openRoom(r: Row) {
  run(async () => {
    sessionStorage.setItem('day', day.value)
    const id =
      props.section === 'lessons'
        ? r.id
        : r.lesson_id ||
          r.lesson ||
          (
            await api(
              props.section === 'schedule'
                ? '/schedule/' + r.id + '/start'
                : '/classes/' + r.id + '/lessons',
              'POST',
            )
          ).id
    room.value = { id, title: r.title || r.name || label('classes', r.class_id) }
  })
}
</script>
<template>
  <section class="panel">
    <div class="section-head wrap">
      <h2>{{ titles[section] }}{{ section === 'schedule' || section === 'lessons' ? '' : t('管理') }}</h2>
      <button v-if="!student && section !== 'lessons'" class="primary" @click="edit()">
        <Plus />{{ section === 'schedule' ? t('新增排课') : t('新建') + titles[section] }}
      </button>
    </div>
    <div class="tools" v-if="section === 'schedule'">
      <button :aria-label="t('前一天')" @click="shift(-1)"><ChevronLeft /></button>
      <input :aria-label="t('日期')" type="date" v-model="day" /><button
        :aria-label="t('后一天')"
        @click="shift(1)"
      >
        <ChevronRight />
      </button>
      <button class="outline" @click="day = local().slice(0, 10)">{{ t('今天') }}</button
      ><button class="link" @click="day = ''">{{ t('全部') }}</button>
    </div>
    <input v-else v-model="query" class="search" :placeholder="t('搜索名称或账号')" />
    <div class="row wrap" v-for="r in rows" :key="r.id">
      <template v-if="section === 'users'">
        <span class="avatar">{{ (r.display_name || r.username)[0] }}</span>
        <div>
          <b>{{ r.display_name || r.username }}</b>
          <p>{{ r.username }}</p>
        </div>
        <span class="badge">{{ roleNames[r.role as keyof typeof roleNames] }}</span>
      </template>
      <template v-if="section === 'classes'">
        <span class="symbol"><BookOpen /></span>
        <div>
          <b>{{ r.name }}</b>
          <p>{{ t('负责教师 ·') }} {{ r.teacher === me?.id ? t('我') : label('users', r.teacher) }}</p>
        </div>
        <button v-if="teacher && r.teacher === me?.id" class="link" @click="openRoom(r)">
          {{ r.lesson ? t('进入课堂') : t('即时开课') }}
        </button>
        <button class="outline" v-if="admin || r.teacher === me?.id" @click="details('roster', r)">
          {{ t('管理名单') }}
        </button>
      </template>
      <template v-if="section === 'courses'">
        <span class="symbol"><BookOpen /></span>
        <div class="grow">
          <b>{{ r.title }}</b
          ><span class="badge" v-if="r.archived">{{ t('已归档') }}</span>
          <p>
            {{ r.description }}
            {{
              offerings(r.id)
                .map((c) => label('classes', c.class_id))
                .join('、') || t('尚未关联班级')
            }}
          </p>
        </div>
        <button v-if="!admin" class="outline" @click="details('files', r)">
          <Paperclip />{{ t('课件') }}
        </button>
        <button v-if="!student && !r.archived" class="link" @click="details('link', r)">
          {{ t('关联班级') }}
        </button>
        <button
          v-if="!student && !r.archived"
          @click="
            mutate('/courses/' + r.id + '/archive', 'POST', t('归档后不能再发布新任务，确认归档？'))
          "
        >
          {{ t('归档') }}
        </button>
      </template>
      <template v-if="section === 'schedule'">
        <span class="symbol"><CalendarDays /></span>
        <div class="grow">
          <b>{{ r.title }}</b> · {{ r.class_name }}
          <p>{{ date(r.starts) }} – {{ date(r.ends) }} · {{ r.username }}</p>
        </div>
        <span class="badge" :class="{ green: r.status === 'LIVE' }">{{ statuses[r.status] }}</span>
        <button
          v-if="!admin && (r.status === 'LIVE' || (teacher && r.status === 'PLANNED'))"
          class="primary"
          @click="openRoom(r)"
        >
          {{ r.lesson_id ? t('进入课堂') : t('开始课堂') }}
        </button>
        <button
          v-if="!student && r.status === 'PLANNED'"
          @click="mutate('/schedule/' + r.id, 'DELETE', t('确定取消本课次？'))"
        >
          {{ t('取消排课') }}
        </button>
      </template>
      <template v-if="section === 'lessons'">
        <span class="symbol"><Video /></span>
        <div class="grow">
          <b
            >{{ r.course_id ? label('courses', r.course_id) : t('即时课堂') }} ·
            {{ label('classes', r.class_id) }}</b
          >
          <p>{{ t('课次 #') }}{{ r.id }} · {{ r.ended ? t('已结束') : t('进行中') }}</p>
        </div>
        <button class="outline" @click="details('attendance', r)">{{ t('签到记录') }}</button>
        <button v-if="!r.ended" class="primary" @click="openRoom(r)">{{ t('进入课堂') }}</button>
      </template>
      <button
        v-if="
          !student &&
          section !== 'lessons' &&
          !r.archived &&
          (!r.status || r.status === 'PLANNED') &&
          (section !== 'classes' || admin || r.teacher === me?.id)
        "
        @click="edit(r)"
        class="link"
      >
        {{ t('编辑').trim() }}
      </button>
    </div>
    <div class="empty" v-if="!rows.length">
      <CalendarDays />{{ section === 'schedule' ? t('暂无课程安排') : t('暂无匹配记录') }}
    </div>
  </section>
  <Modal
    v-if="modal"
    @close="modal = ''"
    :title="
      modal === 'edit'
        ? (form.id ? t('编辑') : t('新增')) + titles[section]
        : (
            {
              roster: t('班级名单'),
              link: t('关联班级'),
              files: t('课程课件'),
              attendance: t('签到记录'),
            } as Row
          )[modal]
    "
  >
    <form v-if="modal === 'edit'" @submit.prevent="save" class="stack">
      <template v-if="section === 'users'">
        <label
          >{{ t('登录账号')
          }}<input v-model.trim="form.username" required pattern="[a-zA-Z0-9_.\-]{1,48}"
        /></label>
        <label>{{ t('姓名') }}<input v-model.trim="form.name" required /></label>
        <label
          >{{ t('角色')
          }}<select v-model="form.role">
            <option v-for="(n, k) in roleNames" :key="k" :value="k">{{ n }}</option>
          </select></label
        >
        <label
          >{{ form.id ? t('重置密码（留空保留原密码）') : t('初始密码')
          }}<input
            type="password"
            minlength="12"
            maxlength="256"
            :placeholder="t('至少 12 位')"
            autocomplete="new-password"
            v-model="form.password"
            :required="!form.id"
        /></label>
      </template>
      <template v-if="section === 'courses'">
        <label>{{ t('课程名称') }}<input required v-model.trim="form.title" /></label
        ><label>{{ t('课程简介') }}<textarea v-model="form.description" /></label>
      </template>
      <label v-if="section === 'classes'"
        >{{ t('班级名称') }}<input required v-model.trim="form.name"
      /></label>
      <label v-if="admin && ['courses', 'classes'].includes(section)"
        >{{ t('负责教师')
        }}<select required v-model="form.teacher">
          <option v-for="u in staff" :key="u.id" :value="u.id">
            {{ u.display_name || u.username }}（{{ u.username }}）
          </option>
        </select></label
      >
      <template v-if="section === 'schedule'">
        <label
          >{{ t('课程')
          }}<select required v-model="form.courseId" @change="form.classId = undefined">
            <option v-for="c in activeCourses" :key="c.id" :value="c.id">{{ c.title }}</option>
          </select></label
        >
        <label
          >{{ t('关联班级')
          }}<select required v-model="form.classId">
            <option v-for="o in offerings(form.courseId)" :key="o.class_id" :value="o.class_id">
              {{ label('classes', o.class_id) }}
            </option>
          </select></label
        >
        <p v-if="!offerings(form.courseId).length">{{ t('请先在课程管理中关联班级') }}</p>
        <label>{{ t('开始时间') }}<input required type="datetime-local" v-model="form.starts" /></label
        ><label>{{ t('结束时间') }}<input required type="datetime-local" v-model="form.ends" /></label>
      </template>
      <button class="primary" :disabled="busy">{{ t('保存') }}</button>
    </form>
    <template v-else-if="modal === 'roster'">
      <form class="tools" @submit.prevent="addStudent">
        <input
          v-model.trim="form.student"
          required
          :aria-label="t('学生登录账号')"
          :placeholder="t('输入学生的完整登录账号')"
        />
        <button class="primary" :disabled="busy || list.length >= 30 || !form.student">
          {{ t('添加学生') }}
        </button>
      </form>
      <p>{{ list.length }} {{ t('/ 30 人') }}</p>
      <div v-for="u in list" class="row" :key="u.id">
        {{ u.display_name }} · {{ u.username
        }}<button
          class="push danger"
          @click="mutate('/classes/' + selected.id + '/students/' + u.id, 'DELETE', t('确认移出班级？'))"
        >
          {{ t('移出') }}
        </button>
      </div>
    </template>
    <template v-else-if="modal === 'link'">
      <div v-for="c in data.classes" :key="c.id" class="row">
        {{ c.name }}
        <small class="push" v-if="offerings(selected.id).some((o) => o.class_id === c.id)">{{
          t('已关联')
        }}</small>
        <button
          v-else
          class="link push"
          :disabled="!admin && c.teacher !== me?.id"
          @click="mutate('/courses/' + selected.id + '/classes/' + c.id, 'PUT')"
        >
          {{ t('关联') }}
        </button>
      </div>
      <p v-if="!data.classes.length">{{ t('请先创建班级') }}</p>
    </template>
    <template v-else-if="modal === 'files'">
      <form
        v-if="teacher && !selected.archived"
        class="stack"
        @submit.prevent="upload"
        :key="list.length"
      >
        <input v-model.trim="form.title" :placeholder="t('课件标题')" required /><input
          type="file"
          required
          @change="file = ($event.target as HTMLInputElement).files?.[0]"
        />
        <button :disabled="busy" class="primary">{{ t('上传课件') }}</button>
      </form>
      <div class="row" v-for="f in list" :key="f.id">
        <button class="link" @click="download(f, true)">{{ f.title }}</button>
        <button class="push" :aria-label="t('下载')" @click="download(f)"><Download /></button
        ><button
          v-if="teacher && !selected.archived"
          :aria-label="t('删除')"
          @click="mutate('/files/' + f.id, 'DELETE', t('确认删除课件？'))"
        >
          <Trash2 />
        </button>
      </div>
      <div v-if="!list.length" class="empty">{{ t('还没有课件') }}</div>
    </template>
    <template v-else>
      <p v-if="!selected.att.rows">{{ t('本节课未发起签到') }}</p>
      <p v-else-if="teacher">
        {{ t('应到') }} {{ selected.att.expected }} {{ t('· 已签到') }} {{ selected.att.present }}
        {{ t('· 缺勤') }}
        {{ selected.att.absent }}
      </p>
      <div class="row" v-for="r in list" :key="r.student">
        {{ r.username
        }}<span class="push">{{
          r.signed_at ? date(r.signed_at) : r.status === 'ABSENT' ? t('缺勤') : t('待签到')
        }}</span>
      </div>
    </template>
  </Modal>
</template>
