<script setup>
import { computed } from 'vue'
import { renderMarkdown } from '@/utils/markdown'

/**
 * 只负责把 markdown 变成 HTML。
 * 单独抽组件是为了流式输出时不拖累整页：回答每来一个 token 只会重算这一个块，
 * 不会让整条消息列表重渲染。
 */
const props = defineProps({
  text: { type: String, default: '' }
})

const html = computed(() => renderMarkdown(props.text))
</script>

<template>
  <div class="md" v-html="html"></div>
</template>
