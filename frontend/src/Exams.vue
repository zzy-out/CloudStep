<script setup lang="ts">
import { t } from './locale'
import { computed, onMounted, ref, watch } from 'vue'
import { ClipboardList, Plus, Pencil, Trash2 } from 'lucide-vue-next'
import Modal from './Modal.vue'
import Attempt from './Attempt.vue'
import {
  api,
  data,
  teacher,
  page,
  courses,
  activeCourses,
  notify,
  report,
  refresh,
  date,
  iso,
  local,
  label,
  statuses,
  type Row,
} from './api'
const course = ref(activeCourses.value[0]?.id || courses.value[0]?.id)
const bank = ref<Row[]>([]),
  papers = ref<Row[]>([]),
  rows = ref<Row[]>([])
const selected = ref<Row>({}),
  f = ref<Row>({}),
  dialog = ref(''),
  busy = ref(false),
  attempt = ref<Row>()
const canEdit = computed(() => activeCourses.value.some((c) => c.id === course.value))
const root = computed(() => '/courses/' + course.value)
const kinds: Row = computed(() => ({ SINGLE: t('单选题'), MULTIPLE: t('多选题'), BOOLEAN: t('判断题') }))
const letter = (i: number) => String.fromCharCode(65 + i)
async function reload() {
  if (page.value !== 'papers' || !course.value) return
  const url = root.value
  try {
    const [a, b] = await Promise.all([api<Row[]>(url + '/questions'), api<Row[]>(url + '/papers')])
    if (url === root.value) {
      bank.value = a
      papers.value = b
    }
  } catch (e) {
    report(e)
  }
}
watch(course, () => {
  bank.value = []
  papers.value = []
  reload()
})
onMounted(reload)
function edit(type: string, row?: Row) {
  selected.value = row || {}
  f.value = row
    ? JSON.parse(JSON.stringify(row.question || row))
    : type === '题目'
      ? { kind: 'SINGLE', options: ['', ''], correct: [] }
      : { items: [] }
  dialog.value = type
}
function toggle(id: number) {
  const items = f.value.items as Row[]
  const i = items.findIndex((x) => x.question === id)
  if (i === -1) items.push({ question: id, points: 5 })
  else items.splice(i, 1)
}
function kindChange() {
  f.value.correct = []
  f.value.options = f.value.kind === 'BOOLEAN' ? ['对', '错'] : ['', '']
}
async function save() {
  busy.value = true
  try {
    if (dialog.value === '发布考试') {
      await api('/exams', 'POST', {
        paperId: selected.value.id,
        classId: f.value.classId,
        starts: iso(f.value.starts),
        ends: iso(f.value.ends),
        minutes: f.value.minutes,
      })
      await refresh()
      notify(t('已发布，可在考试管理查看'))
    } else {
      const id = selected.value.id
      const q = dialog.value === '题目'
      if (q && f.value.correct.length < (f.value.kind === 'MULTIPLE' ? 2 : 1))
        return notify(t('请标记正确答案，多选题至少两项'))
      await api(
        root.value + (q ? '/questions' : '/papers') + (id ? '/' + id : ''),
        id ? 'PUT' : 'POST',
        q ? f.value : { title: f.value.title, items: f.value.items },
      )
      await reload()
    }
    dialog.value = ''
  } catch (e) {
    report(e)
  } finally {
    busy.value = false
  }
}
async function remove(id: number) {
  if (!confirm(t('删除后，尚未发布的试卷需要重新选题。确定删除？'))) return
  try {
    await api(root.value + '/questions/' + id, 'DELETE')
    await reload()
  } catch (e) {
    report(e)
  }
}
async function open(row: Row) {
  try {
    selected.value = row
    if (page.value === 'papers') {
      const preview = await api('/papers/' + row.id)
      rows.value = preview.questions
      f.value = {
        starts: local(),
        ends: local(Date.now() + 3600000),
        minutes: 60,
        maximum: preview.maximum,
      }
      dialog.value = '试卷预览'
    } else if (teacher.value) {
      rows.value = await api<Row[]>('/exams/' + row.id + '/results')
      dialog.value = '班级成绩'
    } else if (row.status === 'SUBMITTED' || row.deadline) attempt.value = row
    else dialog.value = '考试说明'
  } catch (e) {
    report(e)
  }
}
</script>
<template>
  <template v-if="page === 'papers'">
    <div class="tools">
      <label>{{ t('课程') }}</label
      ><select v-model="course" :aria-label="t('课程')">
        <option v-for="c in courses" :value="c.id" :key="c.id">{{ c.title }}</option>
      </select>
    </div>
    <div class="columns">
      <section class="panel">
        <div class="section-head">
          <h2>{{ t('题库 ·') }} {{ bank.length }}</h2>
          <button v-if="canEdit" @click="edit('题目')" class="primary">
            <Plus />{{ t('新增题目') }}
          </button>
        </div>
        <article class="row" v-for="q in bank" :key="q.id">
          <div class="grow">
            <small>{{ kinds[q.question.kind] }}</small>
            <h3>{{ q.question.prompt }}</h3>
            <p
              v-for="(op, i) in q.question.options"
              :key="i"
              :class="{ correct: q.question.correct.includes(i) }"
            >
              {{ letter(Number(i)) }}. {{ q.question.kind === 'BOOLEAN' ? t(op) : op }}
            </p>
          </div>
          <template v-if="canEdit"
            ><button :aria-label="t('编辑题目')" @click="edit('题目', q)"><Pencil /></button
            ><button :aria-label="t('删除题目')" @click="remove(q.id)"><Trash2 /></button
          ></template>
        </article>
        <div class="empty" v-if="!bank.length">{{ course ? t('暂无题目') : t('请先创建课程') }}</div>
      </section>
      <section class="panel">
        <div class="section-head">
          <h2>{{ t('试卷') }}</h2>
          <button v-if="canEdit" class="outline" @click="edit('试卷')"><Plus />{{ t('组卷') }}</button>
        </div>
        <div class="row wrap" v-for="p in papers" :key="p.id">
          <div class="grow">
            <b>{{ p.title }}</b>
            <p>{{ p.items.length }} {{ t('题') }}</p>
          </div>
          <button v-if="canEdit" @click="edit('试卷', p)">{{ t('编辑') }}</button
          ><button class="link" @click="open(p)">{{ t('预览') }}{{ canEdit ? t('与发布') : '' }}</button>
        </div>
        <div class="empty" v-if="!papers.length">{{ t('暂无试卷') }}</div>
      </section>
    </div>
  </template>
  <section v-else class="panel">
    <div class="section-head">
      <h2>{{ teacher ? t('考试管理') : t('考试与成绩') }}</h2>
      <a v-if="teacher" class="primary" href="#papers">{{ t('前往组卷') }}</a>
    </div>
    <div v-for="e in data.exams" :key="e.id" class="row wrap">
      <span class="symbol"><ClipboardList /></span>
      <div class="grow">
        <b>{{ e.title }}</b> · {{ label('classes', e.class_id) }}
        <p>{{ date(e.starts) }} – {{ date(e.ends) }} {{ t('· 限时') }} {{ e.minutes }} {{ t('分钟') }}</p>
      </div>
      <span class="badge" v-if="!teacher">{{
        e.score != null ? e.score + ' / ' + e.maximum + t(' 分') : statuses[e.status]
      }}</span>
      <button
        class="outline"
        @click="open(e)"
        :disabled="!teacher && ['SCHEDULED', 'ABSENT'].includes(e.status)"
      >
        {{
          teacher
            ? '班级成绩'
            : e.score != null
              ? t('查看成绩')
              : e.deadline
                ? t('继续答题')
                : t('进入考试')
        }}
      </button>
    </div>
    <div class="empty" v-if="!data.exams.length"><ClipboardList />{{ t('暂无考试') }}</div>
  </section>
  <Modal v-if="dialog" :title="t(dialog)" @close="dialog = ''">
    <form v-if="dialog === '题目'" class="stack" @submit.prevent="save">
      <label
        >{{ t('题型')
        }}<select v-model="f.kind" @change="kindChange">
          <option v-for="(n, k) in kinds" :value="k" :key="k">{{ n }}</option>
        </select></label
      >
      <label>{{ t('题干') }}<textarea v-model="f.prompt" required /></label>
      <p>{{ t('勾选正确答案') }}</p>
      <div class="tools" v-for="(_, i) in f.options" :key="i">
        <input v-if="f.kind === 'MULTIPLE'" type="checkbox" :value="i" v-model="f.correct" />
        <input
          v-else
          type="radio"
          :checked="f.correct.includes(i)"
          @change="f.correct = [i]"
          name="answer"
        />
        <input
          :value="f.kind === 'BOOLEAN' ? t(f.options[i]) : f.options[i]"
          @input="f.options[i] = ($event.target as HTMLInputElement).value"
          required
          :readonly="f.kind === 'BOOLEAN'"
          :placeholder="t('选项 ') + letter(Number(i))"
        />
        <button
          v-if="f.options.length > 2"
          type="button"
          @click="
            f.options.splice(i, 1);
            f.correct = []
          "
        >
          <Trash2 />
        </button>
      </div>
      <button class="outline" type="button" v-if="f.kind !== 'BOOLEAN'" @click="f.options.push('')">
        {{ t('添加选项') }}
      </button>
      <label>{{ t('解析') }}<textarea v-model="f.explanation" /></label>
      <button class="primary" :disabled="busy">{{ t('保存题目') }}</button>
    </form>
    <form v-else-if="dialog === '试卷'" class="stack" @submit.prevent="save">
      <label>{{ t('试卷名称') }}<input v-model.trim="f.title" required /></label>
      <div v-for="item in f.items" :key="item.question" class="tools">
        <span class="grow">{{
          bank.find((q) => q.id === item.question)?.question.prompt || t('题目已删除，请移除')
        }}</span>
        <input type="number" min="1" required v-model.number="item.points" />{{ t('分')
        }}<button type="button" @click="toggle(item.question)">
          <Trash2 />
        </button>
      </div>
      <p>{{ t('按选择顺序组卷') }}</p>
      <button
        type="button"
        v-for="q in bank"
        :key="q.id"
        :disabled="f.items.some((i: Row) => i.question === q.id)"
        @click="toggle(q.id)"
        class="outline"
      >
        <Plus />{{ q.question.prompt }}
      </button>
      <button class="primary" :disabled="busy || !f.items.length">{{ t('保存试卷') }}</button>
    </form>
    <template v-else-if="dialog === '试卷预览'">
      <b>{{ selected.title }} · {{ f.maximum }} {{ t('分') }}</b>
      <div class="block" v-for="(q, i) in rows" :key="i">
        <b>{{ i + 1 }}. {{ q.question.prompt }}（{{ q.points }} {{ t('分）') }}</b>
        <p
          v-for="(op, j) in q.question.options"
          :key="j"
          :class="{ correct: q.question.correct.includes(j) }"
        >
          {{ letter(Number(j)) }}. {{ q.question.kind === 'BOOLEAN' ? t(op) : op }}
        </p>
      </div>
      <button class="primary" v-if="canEdit" @click="dialog = '发布考试'">{{ t('安排考试') }}</button>
    </template>
    <form v-else-if="dialog === '发布考试'" class="stack" @submit.prevent="save">
      <h3>{{ selected.title }}</h3>
      <label
        >{{ t('班级')
        }}<select required v-model="f.classId">
          <option
            v-for="c in data.courses.filter((c) => c.id === course && c.class_id)"
            :key="c.class_id"
            :value="c.class_id"
          >
            {{ label('classes', c.class_id) }}
          </option>
        </select></label
      >
      <label>{{ t('开始时间') }}<input type="datetime-local" v-model="f.starts" required /></label>
      <label>{{ t('结束时间') }}<input type="datetime-local" v-model="f.ends" required /></label>
      <label
        >{{ t('答题时长（分钟）') }}<input type="number" min="1" v-model.number="f.minutes" required
      /></label>
      <button class="primary" :disabled="busy || !f.classId">{{ t('确认发布') }}</button>
    </form>
    <template v-else-if="dialog === '班级成绩'"
      ><h3>{{ selected.title }}</h3>
      <div v-for="r in rows" :key="r.student" class="row">
        {{ r.username
        }}<span class="push">{{
          r.score != null ? r.score + ' / ' + selected.maximum + t(' 分') : statuses[r.status]
        }}</span>
      </div>
      <div v-if="!rows.length" class="empty">{{ t('班级暂无学生') }}</div>
    </template>
    <template v-else>
      <h3>{{ selected.title }}</h3>
      <div class="block">
        {{ t('满分') }} {{ selected.maximum }} {{ t('分，限时') }} {{ selected.minutes }}
        {{ t('分钟。考试统一于') }} {{ date(selected.ends) }}
        {{ t('结束。每人仅可作答一次，开始后无法暂停。') }}
      </div>
      <button
        class="primary"
        @click="
          attempt = selected;
          dialog = ''
        "
      >
        {{ t('确认开始考试') }}
      </button>
    </template>
  </Modal>
  <Attempt
    v-if="attempt"
    :exam="attempt"
    @exit="
      attempt = undefined;
      refresh()
    "
  />
</template>
