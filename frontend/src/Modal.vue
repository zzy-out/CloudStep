<script setup lang="ts">
import { t } from './locale'
import { onMounted, ref } from 'vue'
import { X } from 'lucide-vue-next'
import { notice } from './api'
defineProps<{ title: string }>()
const emit = defineEmits<{ close: [] }>()
const modal = ref<HTMLDialogElement>()
onMounted(() => modal.value?.showModal())
</script>
<template>
  <dialog ref="modal" @cancel.prevent="emit('close')">
    <div class="section-head">
      <h2>{{ title }}</h2>
      <button type="button" class="icon" :aria-label="t('关闭')" @click="emit('close')"><X /></button>
    </div>
    <div v-if="notice" class="feedback" role="status">{{ notice }}</div>
    <slot />
  </dialog>
</template>
