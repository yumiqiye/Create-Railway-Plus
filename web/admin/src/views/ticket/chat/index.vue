<!--
  ══════════════════════════════════════════════════════
    清 江 铁 路  1 2 3 0 6    QINGJIANG RAILWAY
    版权所有，仿冒必究    All Rights Reserved
  ══════════════════════════════════════════════════════
-->
<template>
  <div>
    <div class="n-layout-page-header">
      <n-card :bordered="false" title="客服会话">
        查看网页与游戏内发起的智能客服对话；转人工的会话可在此直接回复，回复后会话转为已接待。
      </n-card>
    </div>

    <n-card :bordered="false" class="mt-4 chat-layout">
      <div class="chat-list">
        <div class="chat-list-head">
          <n-select
            v-model:value="escalatedOnly"
            :options="filterOptions"
            placeholder="全部会话"
            clearable
            style="width: 140px"
            @update:value="load"
          />
          <n-button size="small" quaternary :loading="loading" @click="load">刷新</n-button>
        </div>
        <div v-if="!visibleSessions.length" class="chat-empty">暂无会话</div>
        <div
          v-for="s in visibleSessions"
          :key="s.id"
          class="chat-item"
          :class="{ active: current?.id === s.id }"
          @click="open(s)"
        >
          <div class="chat-item-top">
            <span class="chat-user">{{ userName(s) }}</span>
            <n-tag v-if="s.escalated" type="warning" size="small" :bordered="false">待人工</n-tag>
          </div>
          <div class="chat-last">{{ s.lastMessage?.text || '（空会话）' }}</div>
          <div class="chat-meta">{{ channelName(s) }} · {{ fmtTime(s.updatedAt) }}</div>
        </div>
      </div>

      <div class="chat-detail">
        <template v-if="current">
          <div class="chat-detail-head">
            <b>{{ userName(current) }}</b>
            <n-tag v-if="current.escalated" type="warning" size="small" :bordered="false">待人工</n-tag>
            <span class="chat-meta">{{ channelName(current) }} · {{ fmtTime(current.updatedAt) }}</span>
          </div>
          <div class="chat-flow" ref="flowRef">
            <div v-for="(m, i) in messages" :key="i" class="chat-msg" :class="m.role">
              <div class="chat-msg-bubble">{{ m.text }}</div>
              <div class="chat-msg-time">{{ roleLabel(m.role) }} · {{ fmtTime(m.at) }}</div>
            </div>
          </div>
          <div class="chat-reply">
            <n-input
              v-model:value="replyText"
              type="textarea"
              :rows="2"
              placeholder="输入人工回复…"
              maxlength="200"
            />
            <n-button type="primary" :loading="replying" @click="sendReply">发送回复</n-button>
          </div>
        </template>
        <n-empty v-else description="选择左侧会话查看对话" style="margin: auto" />
      </div>
    </n-card>
  </div>
</template>

<script lang="ts" setup>
  import { computed, nextTick, onMounted, ref } from 'vue';
  import { NButton, NInput, NTag, useMessage } from 'naive-ui';
  import type { SelectOption } from 'naive-ui';
  import {
    getChatSession,
    getChatSessions,
    replyChat,
    type ChatMessage,
    type ChatSessionDetail,
    type ChatSessionItem,
  } from '@/api/ticket';

  const message = useMessage();
  const loading = ref(false);
  const replying = ref(false);
  const sessions = ref<ChatSessionItem[]>([]);
  const current = ref<ChatSessionDetail | null>(null);
  const messages = ref<ChatMessage[]>([]);
  const replyText = ref('');
  const escalatedOnly = ref<string | null>(null);
  const flowRef = ref<HTMLElement | null>(null);

  const filterOptions: SelectOption[] = [
    { label: '待人工', value: 'escalated' },
    { label: '已接待', value: 'handled' },
  ];

  const visibleSessions = computed(() => {
    if (!escalatedOnly.value) return sessions.value;
    return sessions.value.filter((s) =>
      escalatedOnly.value === 'escalated' ? s.escalated : !s.escalated
    );
  });

  function userName(s: ChatSessionItem) {
    return s.meta?.minecraftName || s.meta?.name || '匿名乘客';
  }
  function channelName(s: ChatSessionItem) {
    const c = s.meta?.channel || 'web';
    return c === 'mod' ? '游戏内' : c === 'web' ? '网页' : c;
  }
  function roleLabel(role: string) {
    return role === 'user' ? '乘客' : role === 'agent' ? '客服' : '智能客服';
  }
  function fmtTime(value?: string) {
    if (!value) return '';
    const d = new Date(value);
    if (Number.isNaN(d.getTime())) return value;
    const pad = (n: number) => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
  }

  async function load() {
    loading.value = true;
    try {
      sessions.value = (await getChatSessions()) || [];
    } catch (e: any) {
      message.error(e?.message || '会话加载失败');
    } finally {
      loading.value = false;
    }
  }

  async function open(s: ChatSessionItem) {
    try {
      const detail = await getChatSession(s.id);
      current.value = detail;
      messages.value = detail.messages || [];
      replyText.value = '';
      await nextTick(() => {
        if (flowRef.value) flowRef.value.scrollTop = flowRef.value.scrollHeight;
      });
    } catch (e: any) {
      message.error(e?.message || '会话详情加载失败');
    }
  }

  async function sendReply() {
    if (!current.value) return;
    const text = replyText.value.trim();
    if (!text) return message.warning('请输入回复内容');
    replying.value = true;
    try {
      const detail = await replyChat(current.value.id, text);
      current.value = detail;
      messages.value = detail.messages || [];
      replyText.value = '';
      message.success('已回复');
      await load();
      await nextTick(() => {
        if (flowRef.value) flowRef.value.scrollTop = flowRef.value.scrollHeight;
      });
    } catch (e: any) {
      message.error(e?.message || '回复失败');
    } finally {
      replying.value = false;
    }
  }

  onMounted(load);
</script>

<style lang="less" scoped>
  .chat-layout {
    display: grid;
    grid-template-columns: 320px 1fr;
    gap: 16px;
    min-height: 520px;
  }
  .chat-list {
    border-right: 1px solid #eef1f6;
    padding-right: 12px;
    display: flex;
    flex-direction: column;
    gap: 8px;
    max-height: 620px;
    overflow-y: auto;
  }
  .chat-list-head {
    display: flex;
    align-items: center;
    gap: 8px;
    justify-content: space-between;
  }
  .chat-empty {
    color: #999;
    text-align: center;
    padding: 40px 0;
  }
  .chat-item {
    border: 1px solid #e8ecf2;
    border-radius: 10px;
    padding: 10px 12px;
    cursor: pointer;
    transition: border-color 0.2s, background 0.2s;
  }
  .chat-item:hover,
  .chat-item.active {
    border-color: #b9d4f5;
    background: #f2f7ff;
  }
  .chat-item-top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 6px;
  }
  .chat-user {
    font-weight: 600;
    color: #253046;
    font-size: 14px;
  }
  .chat-last {
    font-size: 13px;
    color: #555;
    margin-top: 4px;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .chat-meta {
    font-size: 11px;
    color: #999;
    margin-top: 4px;
  }
  .chat-detail {
    display: flex;
    flex-direction: column;
    gap: 12px;
    min-height: 480px;
  }
  .chat-detail-head {
    display: flex;
    align-items: center;
    gap: 10px;
  }
  .chat-flow {
    flex: 1;
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 8px 4px;
    overflow-y: auto;
    max-height: 460px;
  }
  .chat-msg {
    display: flex;
    flex-direction: column;
    max-width: 70%;
  }
  .chat-msg.user {
    align-self: flex-end;
    align-items: flex-end;
  }
  .chat-msg.assistant,
  .chat-msg.agent {
    align-self: flex-start;
    align-items: flex-start;
  }
  .chat-msg-bubble {
    padding: 9px 12px;
    border-radius: 10px;
    font-size: 14px;
    line-height: 1.6;
    white-space: pre-wrap;
    word-break: break-word;
    background: #f2f5fa;
    color: #253046;
  }
  .chat-msg.user .chat-msg-bubble {
    background: #1b64c4;
    color: #fff;
  }
  .chat-msg.agent .chat-msg-bubble {
    background: #e7f7ee;
    color: #1c8a4b;
  }
  .chat-msg-time {
    font-size: 11px;
    color: #999;
    margin-top: 3px;
  }
  .chat-reply {
    display: flex;
    gap: 10px;
    align-items: flex-end;
  }
  .chat-reply .n-input {
    flex: 1;
  }
</style>
