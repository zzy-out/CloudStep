<script setup lang="ts">
import { language, switchLanguage, t } from './locale'
import { computed, onUnmounted, ref, shallowRef } from 'vue'
import { Device, type types } from 'mediasoup-client'
import {
  Video,
  VideoOff,
  Mic,
  MicOff,
  ScreenShare,
  Hand,
  LogOut,
  Users,
  CheckSquare,
  Volume2,
  X,
} from 'lucide-vue-next'
import { api, ApiError, me, notify, report, teacher, type Row } from './api'
const props = defineProps<{ lesson: Row }>()
const emit = defineEmits<{ exit: [] }>()
const base = '/lessons/' + props.lesson.id
const actor = me.value!.id
const ready = ref(false),
  busy = ref(false),
  message = ref(''),
  roster = ref(window.innerWidth > 760),
  connection = ref(''),
  blocked = ref(false)
const state = ref<Row>({ members: [], allowed: [], producers: [] }),
  attendance = ref<Row>({})
const preview = shallowRef<MediaStream>(),
  volume = ref(0)
const streams = shallowRef<Record<string, MediaStream>>({})
const outgoing = new Map<string, types.Producer>()
const incoming = new Map<string, types.Consumer>()
let send: types.Transport | undefined, recv: types.Transport | undefined, device: Device
let ws: WebSocket | undefined,
  pulse: number,
  reconnect: number,
  renewal: number,
  meter: number,
  context: AudioContext | undefined
let syncing = false,
  again = false,
  closed = false,
  publishing = false,
  grantUsed = '',
  failed = false
let previewGeneration = 0
const people = computed<Row[]>(() => state.value.members)
const tracks = computed<Row[]>(() => state.value.producers)
const visuals = computed(() =>
  tracks.value
    .filter((p) => p.source !== 'mic' && streams.value[p.id])
    .sort((a, b) => Number(b.source === 'screen') - Number(a.source === 'screen')),
)
const owner = (id: number) => people.value.find((p) => p.id === id)?.name || t('成员')
const active = computed(() => tracks.value.find((p) => p.source === 'screen'))
const own = (source: string) => tracks.value.some((p) => p.actor === actor && p.source === source)
const myGrant = computed(() => state.value.grant && (!teacher.value || state.value.preparing === actor))
const screenLabel = computed(() =>
  own('screen')
    ? t('停止共享')
    : myGrant.value
      ? t('开始共享')
      : teacher.value
        ? active.value
          ? t('接管共享')
          : t('共享屏幕')
        : state.value.request
          ? t('撤回申请')
          : t('申请共享'),
)
const delay = (ms: number) => new Promise((r) => setTimeout(r, ms))
function stopPreview() {
  previewGeneration++
  clearInterval(meter)
  context?.close()
  context = undefined
  preview.value?.getTracks().forEach((t) => t.stop())
  preview.value = undefined
  volume.value = 0
}
async function checkDevice(camera: boolean) {
  stopPreview()
  const generation = previewGeneration
  try {
    const stream = await navigator.mediaDevices.getUserMedia({ video: camera, audio: !camera })
    if (closed || busy.value || ready.value || generation !== previewGeneration) {
      stream.getTracks().forEach((t) => t.stop())
      return
    }
    preview.value = stream
    if (!camera) {
      context = new AudioContext()
      const meterNode = context.createAnalyser()
      context.createMediaStreamSource(stream).connect(meterNode)
      const buf = new Uint8Array(meterNode.frequencyBinCount)
      meter = window.setInterval(() => {
        meterNode.getByteFrequencyData(buf)
        volume.value = Math.min(100, Math.max(...buf) / 2)
      }, 100)
    }
    message.value = camera ? t('摄像头画面仅自己可见') : t('请说话，观察麦克风音量')
  } catch {
    message.value = t('设备不可用，检查浏览器权限后重试。仍可进入课堂收听。')
  }
}
function sound() {
  const ctx = new AudioContext()
  const osc = ctx.createOscillator(),
    gain = ctx.createGain()
  gain.gain.value = 0.09
  osc.connect(gain).connect(ctx.destination)
  osc.start()
  osc.stop(ctx.currentTime + 0.4)
  osc.onended = () => ctx.close()
}
const command = (action: string, body: Row = {}) =>
  api(base + '/media', 'POST', { action, connection: connection.value, ...body })
function clearTrack(id: string) {
  streams.value[id]?.getTracks().forEach((t) => t.stop())
  const remaining = { ...streams.value }
  delete remaining[id]
  streams.value = remaining
}
function drop(source: string) {
  const p = outgoing.get(source)
  if (!p) return
  outgoing.delete(source)
  p.close()
  clearTrack(p.id)
}
function teardown() {
  clearInterval(pulse)
  clearInterval(renewal)
  clearTimeout(reconnect)
  if (ws) {
    ws.onclose = null
    ws.close()
    ws = undefined
  }
  stopPreview()
  for (const key of outgoing.keys()) drop(key)
  for (const consumer of incoming.values()) consumer.close()
  incoming.clear()
  send?.close()
  recv?.close()
  streams.value = {}
  ready.value = false
}
function socket() {
  if (!ready.value || closed) return
  const s = new WebSocket(
    (location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws/lessons',
  )
  ws = s
  s.onopen = () => s.send(JSON.stringify({ lesson: props.lesson.id }))
  s.onmessage = () => sync()
  s.onclose = () => {
    if (!closed && ready.value) reconnect = window.setTimeout(socket, 2500)
  }
}
async function sync() {
  if (!ready.value || closed) return
  if (syncing) {
    again = true
    return
  }
  syncing = true
  try {
    const [next, att] = await Promise.all([command('state'), api(base + '/attendance')])
    if (closed || !ready.value) return
    if (next.rejected && !state.value.rejected) notify(t('教师未同意本次共享申请'))
    if (next.handRejected && !state.value.handRejected) notify(t('连麦申请未通过'))
    if (next.grant && !state.value.grant && !teacher.value) notify(t('教师已同意共享，请点击开始共享'))
    if (!teacher.value && next.allowed.some((s: string) => !state.value.allowed.includes(s)))
      notify(t('已获连麦许可，可手动开启设备'))
    if (
      teacher.value &&
      (next.requests.length > state.value.requests?.length ||
        next.hands.length > state.value.hands?.length)
    )
      roster.value = true
    state.value = next
    attendance.value = att
    message.value = ''
    const live = (id: string) => tracks.value.some((p) => p.id === id)
    for (const [source, p] of outgoing) {
      if (!publishing && !live(p.id)) drop(source)
    }
    for (const [id, c] of incoming)
      if (!live(id)) {
        c.close()
        incoming.delete(id)
        clearTrack(id)
      }
    for (const track of tracks.value) {
      if (track.actor === actor || incoming.has(track.id) || !recv || recv.closed) continue
      try {
        const options = await command('consume', {
          producerId: track.id,
          rtpCapabilities: device.recvRtpCapabilities,
        })
        const c = await recv.consume(options as types.ConsumerOptions)
        incoming.set(track.id, c)
        streams.value = { ...streams.value, [track.id]: new MediaStream([c.track]) }
        await command('resume', { producerId: track.id })
      } catch {
        incoming.get(track.id)?.close()
        incoming.delete(track.id)
        clearTrack(track.id)
        await command('unsubscribe', { producerId: track.id }).catch(() => {})
        message.value = t('部分媒体暂时无法播放，正在重试')
      }
    }
  } catch (e) {
    if (closed) return
    if (e instanceof ApiError && e.status === 410) {
      notify(t('课堂已结束'))
      emit('exit')
    } else if (e instanceof ApiError && [403, 409].includes(e.status) && !state.value.members.length) {
      message.value = t('连接已失效，请重新加入')
    } else {
      message.value = t('同步中断，正在重试')
      try {
        await command('state')
      } catch (err) {
        if (err instanceof ApiError && [403, 409, 410].includes(err.status)) {
          teardown()
          message.value = t('连接已失效，请重新加入')
          failed = true
        }
      }
    }
  } finally {
    syncing = false
    if (again) {
      again = false
      void sync()
    }
  }
}
function wire(transport: types.Transport, direction: string) {
  transport.on('connect', ({ dtlsParameters }, ok, bad) => {
    command('connect', { direction, dtlsParameters }).then(() => ok(), bad)
  })
  transport.on('connectionstatechange', (status) => {
    if (status === 'failed' && !closed) {
      teardown()
      message.value = t('媒体连接中断，请重新加入')
      failed = true
    }
  })
}
async function join() {
  if (busy.value) return
  busy.value = true
  stopPreview()
  message.value = ''
  try {
    const joined = await command('join')
    connection.value = joined.connection
    device = new Device()
    await device.load({ routerRtpCapabilities: joined.rtpCapabilities })
    const options = async (direction: string) =>
      ({
        ...(await command('transport', { direction })),
        iceServers: joined.iceServers,
      }) as types.TransportOptions
    send = device.createSendTransport(await options('send'))
    recv = device.createRecvTransport(await options('recv'))
    wire(send, 'send')
    wire(recv, 'recv')
    send.on('produce', ({ appData, rtpParameters }, ok, bad) => {
      command('produce', { source: appData.source, grant: appData.grant, rtpParameters }).then(
        (r) => ok({ id: r.id }),
        bad,
      )
    })
    if (closed) {
      teardown()
      return
    }
    ready.value = true
    failed = false
    socket()
    pulse = window.setInterval(sync, 8000)
    renewal = window.setInterval(async () => {
      try {
        const { iceServers } = await command('iceServers')
        if (iceServers.length)
          await Promise.all([
            send?.updateIceServers({ iceServers }),
            recv?.updateIceServers({ iceServers }),
          ])
      } catch (e) {
        report(e)
      }
    }, 3000000)
    await sync()
  } catch (e) {
    teardown()
    if (connection.value) command('leave').catch(() => {})
    message.value = (e as Error).message || t('加入失败，请使用支持 WebRTC 的浏览器')
  } finally {
    busy.value = false
  }
}
async function act(action: string, params: Row = {}) {
  try {
    await command(action, params)
    await sync()
  } catch (e) {
    report(e)
    void sync()
  }
}
async function stop(source: string) {
  const p = outgoing.get(source)
  drop(source)
  if (source === 'screen') await act('stop', { grant: grantUsed || state.value.active })
  else if (p) await act('unpublish', { source, producerId: p.id })
}
async function publish(source: string) {
  if (publishing) return
  if (own(source)) return stop(source)
  const share = source === 'screen'
  publishing = true
  let track: MediaStreamTrack | undefined
  try {
    const grant = share ? state.value.grant : undefined
    if (share) grantUsed = grant
    const stream = share
      ? await navigator.mediaDevices.getDisplayMedia({ video: true, audio: false })
      : await navigator.mediaDevices.getUserMedia({ audio: source === 'mic', video: source === 'camera' })
    track = stream.getTracks()[0]
    if (closed || !send || send.closed) {
      track.stop()
      return
    }
    const p = await send.produce({ track, appData: { source, grant } })
    outgoing.set(source, p)
    p.on('trackended', () => {
      if (outgoing.get(source) === p) void stop(source)
    })
    if (share) {
      for (let n = 0; n < 35; n++) {
        try {
          await command('activate', { grant })
          break
        } catch (e) {
          if (!(e instanceof ApiError) || e.status !== 409 || n === 34) throw e
          await delay(140)
        }
      }
    }
    streams.value = { ...streams.value, [p.id]: stream }
  } catch (e) {
    track?.stop()
    drop(source)
    if (share) await command('stop', { grant: grantUsed }).catch(() => {})
    notify(e instanceof DOMException ? t('未开启设备或已取消选择') : (e as Error).message)
  } finally {
    publishing = false
    void sync()
  }
}
async function grant(target: number, request?: string) {
  if (
    active.value &&
    !confirm(
      t('准备从 ') + owner(active.value.actor) + t(' 切换至 ') + owner(target) + t(' 共享，确认？'),
    )
  )
    return
  await act(request ? 'approve' : 'grant', { target, request, replace: state.value.active })
  if (target === actor && myGrant.value) notify(t('准备完成，请点击“开始共享”选择窗口'))
}
function confirmKick(m: Row) {
  if (confirm(t('确认将 ') + m.name + t(' 移出本节课？'))) void act('kick', { target: m.id })
}
function share() {
  if (own('screen') || myGrant.value) return publish('screen')
  if (teacher.value) return grant(actor)
  return state.value.request ? act('cancel', { request: state.value.request }) : act('request')
}
async function attend(action: string) {
  try {
    await api(
      base + '/attendance' + action,
      'POST',
      action === '/sign' ? { connection: connection.value } : undefined,
    )
    await sync()
  } catch (e) {
    report(e)
  }
}
async function leave(end = false) {
  if (end && !confirm(t('结束后所有成员将离开课堂，确认下课？'))) return
  if (end)
    try {
      await command('end')
    } catch (e) {
      report(e)
      return
    }
  closed = true
  if (ready.value && !end) command('leave').catch(() => {})
  teardown()
  emit('exit')
}
function play() {
  blocked.value = false
  document
    .querySelectorAll('video,audio')
    .forEach((el) => (el as HTMLMediaElement).play().catch(() => (blocked.value = true)))
}
onUnmounted(() => {
  closed = true
  teardown()
})
</script>
<template>
  <section class="live fullscreen">
    <header class="top">
      <button type="button" @click="switchLanguage">{{ language === 'zh' ? 'English' : '中文' }}</button>
      <Video /><strong>{{ lesson.title }}</strong
      ><small>{{ t('课次 #') }}{{ lesson.id }}</small
      ><span class="spacer" />
      <button v-if="ready" @click="roster = !roster"><Users />{{ t('成员') }} {{ people.length }}</button>
      <button @click="leave()" :aria-label="t('离开课堂')"><X /></button>
    </header>
    <main v-if="!ready" class="check">
      <h2>{{ t('上课前检查') }}</h2>
      <div class="preview">
        <video
          v-if="preview?.getVideoTracks().length"
          :srcObject="preview"
          muted
          autoplay
          playsinline
        /><VideoOff v-else />
      </div>
      <progress v-if="preview?.getAudioTracks().length" max="100" :value="volume" />
      <div class="tools wrap">
        <button @click="checkDevice(true)"><Video />{{ t('检查摄像头') }}</button
        ><button @click="checkDevice(false)"><Mic />{{ t('测试麦克风') }}</button
        ><button @click="sound"><Volume2 />{{ t('试听') }}</button>
      </div>
      <p>{{ message || t('设备默认关闭，检查结果仅自己可见。') }}</p>
      <button :disabled="busy" class="primary wide" @click="join">
        {{ busy ? t('正在连接…') : failed ? t('重新加入') : t('进入课堂') }}
      </button>
    </main>
    <template v-else>
      <div class="theater">
        <div class="stage">
          <div v-if="message" class="warning">{{ message }}</div>
          <button v-if="blocked" class="primary" @click="play">{{ t('点击恢复播放') }}</button>
          <div v-if="!visuals.length" class="empty"><VideoOff />{{ t('等待开启摄像头或共享屏幕') }}</div>
          <div class="screen" v-for="(p, i) in visuals" :class="{ major: i === 0 }" :key="p.id">
            <video autoplay playsinline muted :srcObject="streams[p.id]" /><span
              >{{ owner(p.actor) }}{{ p.source === 'screen' ? t(' · 共享中') : '' }}</span
            >
          </div>
          <template v-for="p in tracks" :key="p.id">
            <audio
              v-if="p.source === 'mic' && p.actor !== actor && streams[p.id]"
              autoplay
              :srcObject="streams[p.id]"
              @canplay="($event.target as HTMLMediaElement).play().catch(() => (blocked = true))"
            />
          </template>
        </div>
        <aside v-if="roster" class="roster">
          <div class="section-head">
            <b>{{ t('课堂成员 ·') }} {{ people.length }}</b
            ><button :aria-label="t('收起成员')" @click="roster = false"><X /></button>
          </div>
          <div v-if="teacher" class="tools wrap">
            <button @click="act('muteAll')">{{ t('全员静音') }}</button>
            <button v-if="state.grant" @click="act('stop', { grant: state.grant })">
              {{ t('撤回共享许可') }}
            </button>
            <button v-if="active" @click="act('stop', { grant: state.active })">
              {{ t('停止当前共享') }}
            </button>
          </div>
          <div v-for="r in state.requests" :key="r.request" class="member">
            {{ owner(r.actor) }} {{ t('申请共享') }}
            <div class="tools">
              <button @click="grant(r.actor, r.request)">{{ t('同意') }}</button
              ><button @click="act('reject', { target: r.actor, request: r.request })">
                {{ t('拒绝') }}
              </button>
            </div>
          </div>
          <div v-for="r in state.hands" :key="r.hand" class="member">
            {{ owner(r.actor) }} {{ t('已举手') }}
            <div class="tools wrap">
              <button
                v-for="a in [
                  { n: '开麦', s: ['mic'] },
                  { n: '视频', s: ['camera'] },
                  { n: '音视频', s: ['camera', 'mic'] },
                  { n: '拒绝', s: [] },
                ]"
                :key="a.n"
                @click="act('resolveHand', { target: r.actor, hand: r.hand, sources: a.s })"
              >
                {{ t(a.n) }}
              </button>
            </div>
          </div>
          <div class="member" v-for="m in people" :key="m.id">
            <b>{{ m.name }}</b> {{ m.teacher ? t('教师') : '' }} {{ actor === m.id ? t('（我）') : '' }}
            {{ active?.actor === m.id ? t('共享中') : '' }}
            <div v-if="teacher && !m.teacher" class="tools wrap">
              <button @click="grant(m.id)">{{ t('允许共享') }}</button>
              <button @click="act('allow', { target: m.id, source: 'mic', enabled: false })">
                {{ t('静音') }}
              </button>
              <button @click="act('endCall', { target: m.id })">{{ t('结束连麦') }}</button>
              <button @click="confirmKick(m)">{{ t('移出') }}</button>
            </div>
          </div>
          <p v-if="teacher && attendance.rows">
            {{ t('签到') }} {{ attendance.present }} / {{ attendance.expected }}
          </p>
          <p v-if="myGrant">{{ t('全班将看到所选内容，请关闭私人信息。') }}</p>
        </aside>
      </div>
      <footer class="controls">
        <button :disabled="!state.allowed.includes('mic')" @click="publish('mic')">
          <Mic v-if="own('mic')" /><MicOff v-else />{{ t('麦克风') }}
        </button>
        <button :disabled="!state.allowed.includes('camera')" @click="publish('camera')">
          <Video v-if="own('camera')" /><VideoOff v-else />{{ t('摄像头') }}
        </button>
        <button
          v-if="!teacher"
          @click="state.hand ? act('withdraw', { hand: state.hand }) : act('raise')"
        >
          <Hand />{{ state.hand ? t('撤回举手') : t('举手') }}
        </button>
        <button @click="share" :class="{ chosen: myGrant }"><ScreenShare />{{ screenLabel }}</button>
        <button
          v-if="teacher"
          :disabled="attendance.status === 'CLOSED'"
          @click="attend(attendance.status === 'OPEN' ? '/close' : '')"
        >
          <CheckSquare />{{
            attendance.status === 'OPEN'
              ? t('结束签到')
              : attendance.status === 'CLOSED'
                ? t('签到结束')
                : t('发起签到')
          }}
        </button>
        <button
          v-else
          :disabled="attendance.status !== 'OPEN' || attendance.present"
          @click="attend('/sign')"
        >
          <CheckSquare />{{ attendance.present ? t('已签到') : t('签到') }}
        </button>
        <button class="danger" @click="leave(teacher)">
          <LogOut />{{ teacher ? t('结束课堂') : t('离开课堂') }}
        </button>
      </footer>
    </template>
  </section>
</template>
