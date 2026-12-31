<script setup lang="ts">
import { language, locale, switchLanguage, t } from './locale'
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { Clock3, X } from 'lucide-vue-next'
import { api, ApiError, report, notify, date, type Row } from './api'
const props = defineProps<{ exam: Row }>()
const emit = defineEmits<{ exit: [] }>()
const base = '/exams/' + props.exam.id
const record = ref<Row>(),
  index = ref(0),
  dirty = ref(new Set<number>()),
  saving = new Set<number>()
const current = computed(() => record.value?.questions[index.value])
const finished = computed(() => record.value?.attempt.score != null)
const remaining = ref(0),
  busy = ref(false),
  offline = ref(false)
const time = computed(() =>
  [Math.floor(remaining.value / 3600), Math.floor(remaining.value / 60) % 60, remaining.value % 60]
    .map((v) => String(v).padStart(2, '0'))
    .join(':'),
)
const letters = (items: number[]) =>
  items.map((i) => String.fromCharCode(65 + i)).join(locale.value === 'en-US' ? ', ' : '、') || t('未答')
let end = 0,
  interval: number,
  expired = false
let disposed = false
async function load(action: string) {
  busy.value = true
  try {
    const result = await api(base + '/' + action, action === 'attempt' ? 'GET' : 'POST')
    record.value = result
    index.value = 0
    end = performance.now() + Date.parse(result.attempt.deadline) - Date.parse(result.serverTime)
    remaining.value = Math.max(0, Math.ceil((end - performance.now()) / 1000))
    expired = false
    dirty.value.clear()
    offline.value = false
  } catch (e) {
    report(e)
    if (!record.value) emit('exit')
    else offline.value = true
  } finally {
    busy.value = false
  }
}
async function save(i: number) {
  if (saving.has(i) || finished.value || expired) return
  const answer = record.value!.questions[i].answer
  const rev = answer.revision
  saving.add(i)
  try {
    await api(base + '/answers/' + i, 'PUT', answer)
    if (answer.revision === rev) dirty.value.delete(i)
    if (!dirty.value.size) offline.value = false
  } catch (e) {
    offline.value = true
    if (e instanceof ApiError && e.status === 409) {
      notify(t('答案版本已变化，请恢复服务器答卷后核对'))
    }
  } finally {
    saving.delete(i)
    if (rev !== answer.revision) void save(i)
  }
}
function choose(i: number) {
  if (!remaining.value || finished.value || busy.value) return
  const q = current.value,
    a = q.answer
  a.choices =
    q.kind === 'MULTIPLE'
      ? a.choices.includes(i)
        ? a.choices.filter((v: number) => v !== i)
        : [...a.choices, i]
      : [i]
  a.revision++
  dirty.value.add(index.value)
  void save(index.value)
}
function retry() {
  if (expired) void load('attempt')
  else for (const i of dirty.value) void save(i)
}
function restore() {
  if (!dirty.value.size || confirm(t('这将覆盖未同步的选择。确认恢复服务器答卷？'))) void load('attempt')
}
async function submit() {
  if (dirty.value.size) {
    retry()
    return notify(t('请等待答案同步完成后交卷'))
  }
  const left = record.value!.questions.filter((q: Row) => !q.answer.choices.length).length
  if (confirm(t('还有 ') + left + t(' 题未答，交卷后无法修改。确认交卷？'))) await load('submit')
}
function exit() {
  if (
    !finished.value &&
    !confirm(
      dirty.value.size ? t('有未保存的答案，确定退出？') : t('退出后计时继续，可以稍后返回。确定退出？'),
    )
  )
    return
  emit('exit')
}
function prevent(e: BeforeUnloadEvent) {
  if (dirty.value.size) {
    e.preventDefault()
    e.returnValue = true
  }
}
onMounted(async () => {
  window.addEventListener('beforeunload', prevent)
  window.addEventListener('online', retry)
  await load(props.exam.deadline ? 'attempt' : 'start')
  await nextTick()
  if (disposed) return
  interval = window.setInterval(() => {
    if (!record.value || finished.value || busy.value) return
    remaining.value = Math.max(0, Math.ceil((end - performance.now()) / 1000))
    if (!remaining.value && !expired) {
      expired = true
      void load('attempt')
    }
  }, 1000)
})
onUnmounted(() => {
  disposed = true
  clearInterval(interval)
  window.removeEventListener('beforeunload', prevent)
  window.removeEventListener('online', retry)
})
</script>
<template>
  <section class="fullscreen exam">
    <header class="top">
      <button type="button" @click="switchLanguage">{{ language === 'zh' ? 'English' : '中文' }}</button>
      <b>{{ exam.title }}</b
      ><span class="spacer" />
      <template v-if="!finished && record">
        <small>{{ offline ? t('未同步') : dirty.size ? t('正在保存') : t('已保存') }}</small>
        <button v-if="offline" class="link" @click="retry">{{ t('重试') }}</button>
        <button v-if="offline" @click="restore">{{ t('恢复服务器答卷') }}</button>
        <b class="tools"><Clock3 />{{ time }}</b>
      </template>
      <button @click="exit" :aria-label="t('退出考试')"><X /></button>
    </header>
    <div v-if="record" class="content">
      <div v-if="finished" class="panel">
        <h2>{{ t('考试成绩') }}</h2>
        <h1>{{ record.attempt.score }} / {{ record.maximum }} {{ t('分') }}</h1>
        <p v-if="!record.questions.length">{{ t('考试统一结束后可查看解析 ·') }} {{ date(exam.ends) }}</p>
        <div v-for="(q, i) in record.questions" :key="i" class="block">
          <b>{{ Number(i) + 1 }}. {{ q.prompt }} · {{ q.earned }} / {{ q.points }} {{ t('分') }}</b>
          <p v-for="(op, k) in q.options" :key="k">
            {{ letters([Number(k)]) }}. {{ q.kind === 'BOOLEAN' ? t(op) : op }}
          </p>
          <p>
            {{ t('我的答案') }} {{ letters(q.answer.choices) }}　{{ t('正确答案') }}
            {{ letters(q.correct) }}
          </p>
          <p>{{ q.explanation }}</p>
        </div>
        <button class="primary" @click="exit">{{ t('返回考试列表') }}</button>
      </div>
      <div class="columns" v-else-if="current">
        <section class="panel stack">
          <small
            >{{ t('第') }} {{ index + 1 }} {{ t('题 ·') }}
            {{
              current.kind === 'MULTIPLE'
                ? t('多选题')
                : current.kind === 'BOOLEAN'
                  ? t('判断题')
                  : t('单选题')
            }}
            · {{ current.points }} {{ t('分') }}</small
          >
          <h2>{{ current.prompt }}</h2>
          <button
            v-for="(op, i) in current.options"
            :key="i"
            class="option"
            :class="{ chosen: current.answer.choices.includes(i) }"
            @click="choose(Number(i))"
          >
            <b>{{ letters([Number(i)]) }}</b
            >{{ current.kind === 'BOOLEAN' ? t(op) : op }}
          </button>
          <div class="tools">
            <button class="outline" :disabled="!index" @click="index--">{{ t('上一题') }}</button>
            <button
              class="primary push"
              :disabled="index + 1 === record.questions.length"
              @click="index++"
            >
              {{ t('下一题') }}
            </button>
          </div>
        </section>
        <section class="panel stack">
          <h2>{{ t('答题卡') }}</h2>
          <div class="tools wrap">
            <button
              v-for="(q, i) in record.questions"
              :key="i"
              :class="['outline', { chosen: q.answer.choices.length }]"
              @click="index = Number(i)"
            >
              {{ Number(i) + 1 }}
            </button>
          </div>
          <button class="primary" :disabled="busy || !remaining" @click="submit">{{ t('交卷') }}</button>
        </section>
      </div>
    </div>
  </section>
</template>
