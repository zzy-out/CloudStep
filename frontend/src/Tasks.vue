<script setup lang="ts">
import { computed, ref } from 'vue'
import { Plus, NotebookPen, Download } from 'lucide-vue-next'
import Modal from './Modal.vue'
import {
  activeCourses,
  api,
  data,
  date,
  download,
  iso,
  label,
  local,
  notify,
  refresh,
  report,
  statuses,
  student,
  teacher,
  type Row,
} from './api'
const dialog = ref(''),
  task = ref<Row>({}),
  form = ref<Row>({}),
  detail = ref<Row>({}),
  busy = ref(false)
const classes = computed(() =>
  data.value.courses.filter((c) => c.id === form.value.courseId && c.class_id),
)
const late = (r: Row) => Date.parse(r.deadline) <= Date.now()
function create() {
  form.value = { maximum: 100, deadline: local(Date.now() + 86400000) }
  dialog.value = '发布作业'
}
async function open(item: Row) {
  try {
    detail.value = await api('/homework/' + item.id)
    task.value = detail.value.task
    form.value = {
      content: detail.value.submissions[0]?.content || '',
      deadline: local(task.value.deadline),
    }
    dialog.value = task.value.title
  } catch (e) {
    report(e)
  }
}
async function save(kind: string, row?: Row, event?: Event) {
  if (busy.value) return
  const base = '/homework/' + task.value.id
  const body = form.value
  busy.value = true
  try {
    if (kind === 'create') {
      await api('/homework', 'POST', { ...body, deadline: iso(body.deadline) })
      dialog.value = ''
    }
    if (kind === 'extend') await api(base + '/deadline', 'PUT', { deadline: iso(body.deadline) })
    if (kind === 'submit') {
      if (row?.revision && !confirm('将替换原有内容和所有附件，并重新等待批改，确定提交？')) return
      const fields = new FormData(event!.target as HTMLFormElement)
      const files = fields.getAll('files') as File[]
      if (!files[0]?.name) fields.delete('files')
      if (!body.content?.trim() && !fields.has('files')) return notify('请填写作业内容或选择附件')
      await api(base + '/submissions', 'POST', fields)
    }
    if (kind === 'grade' && row)
      await api(base + '/submissions/' + row.student, 'PUT', {
        revision: row.revision,
        score: row.score,
        feedback: row.feedback,
      })
    if (kind !== 'create') await open(task.value)
    await refresh()
    notify('保存成功')
  } catch (e) {
    report(e)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="panel">
    <div class="section-head">
      <h2>{{ teacher ? '作业管理' : '我的作业' }}</h2>
      <button v-if="teacher" class="primary" @click="create"><Plus />发布作业</button>
    </div>
    <div class="row wrap" v-for="item in data.homework" :key="item.id">
      <span class="symbol"><NotebookPen /></span>
      <div class="grow">
        <b>{{ item.title }}</b>
        <p>
          {{ label('courses', item.course_id) }} · {{ label('classes', item.class_id) }} ·
          {{ date(item.deadline) }} 截止
        </p>
      </div>
      <span v-if="student" class="badge">{{
        item.score != null
          ? item.score + ' / ' + item.maximum + ' 分'
          : item.revision
            ? '待批改'
            : late(item)
              ? '已截止'
              : '待提交'
      }}</span>
      <button class="outline" @click="open(item)">{{ teacher ? '查看与批改' : '查看作业' }}</button>
    </div>
    <div class="empty" v-if="!data.homework.length"><NotebookPen />暂无作业</div>
  </section>
  <Modal v-if="dialog" :title="dialog" @close="dialog = ''">
    <form
      v-if="dialog === '发布作业' && 'maximum' in form"
      class="stack"
      @submit.prevent="save('create')"
    >
      <label
        >课程<select required v-model="form.courseId" @change="form.classId = undefined">
          <option v-for="c in activeCourses" :key="c.id" :value="c.id">{{ c.title }}</option>
        </select></label
      >
      <label
        >班级<select required v-model="form.classId">
          <option v-for="c in classes" :key="c.class_id" :value="c.class_id">
            {{ label('classes', c.class_id) }}
          </option>
        </select></label
      >
      <label>作业标题<input required v-model.trim="form.title" /></label
      ><label>作业要求<textarea required v-model="form.instructions" /></label>
      <label>满分<input type="number" required min="1" v-model.number="form.maximum" /></label>
      <label>截止时间<input type="datetime-local" required v-model="form.deadline" /></label>
      <button class="primary" :disabled="busy">确认发布</button>
    </form>
    <template v-else>
      <p>{{ date(task.deadline) }} 截止 · 满分 {{ task.maximum }} 分</p>
      <div class="block">{{ task.instructions }}</div>
      <form class="tools" v-if="teacher" @submit.prevent="save('extend')">
        <input type="datetime-local" required v-model="form.deadline" /><button
          class="outline"
          :disabled="busy"
        >
          修改截止时间
        </button>
      </form>
      <section v-for="s in detail.submissions" :key="s.student + '-' + s.revision" class="submission">
        <div class="section-head">
          <b>{{ student ? '我的提交' : s.username }}</b
          ><span class="badge">{{ statuses[s.status] }}</span>
        </div>
        <p v-if="s.revision">第 {{ s.revision }} 次提交 · {{ date(s.submitted_at) }}</p>
        <div v-if="s.content" class="block">{{ s.content }}</div>
        <button
          class="link"
          v-for="f in detail.files.filter((a: Row) => a.student === s.student)"
          :key="f.id"
          @click="download(f)"
        >
          <Download />{{ f.filename }}
        </button>
        <form v-if="teacher && s.revision" class="stack" @submit.prevent="save('grade', s)">
          <label
            >得分<input required type="number" min="0" :max="task.maximum" v-model.number="s.score"
          /></label>
          <label>评语<textarea v-model="s.feedback" /></label
          ><button class="primary" :disabled="busy">保存批改</button>
        </form>
        <div v-if="student && s.score != null" class="block">
          <b>得分 {{ s.score }} / {{ task.maximum }}</b>
          <p>{{ s.feedback }}</p>
        </div>
        <form v-if="student && !late(task)" class="stack" @submit.prevent="save('submit', s, $event)">
          <label>作业内容<textarea name="content" v-model="form.content" /></label>
          <label>添加附件<input type="file" multiple name="files" /></label>
          <button class="primary" :disabled="busy">{{ s.revision ? '重新提交' : '提交作业' }}</button>
        </form>
      </section>
    </template>
  </Modal>
</template>
