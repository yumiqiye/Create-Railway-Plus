<!--
  ══════════════════════════════════════════════════════
    清 江 铁 路  1 2 3 0 6    QINGJIANG RAILWAY
    版权所有，仿冒必究    All Rights Reserved
  ══════════════════════════════════════════════════════
-->
<template>
  <div>
    <div class="n-layout-page-header">
      <n-card :bordered="false" title="地铁票卡管理">
        查看地铁储值卡余额与单程票记录；可对储值卡后台充值。游戏内刷卡扣费与检票以模组端为准。
      </n-card>
    </div>

    <n-card :bordered="false" class="mt-4">
      <n-tabs v-model:value="tab" type="line" @update:value="load">
        <n-tab-pane name="cards" tab="储值卡" />
        <n-tab-pane name="tickets" tab="单程票" />
      </n-tabs>

      <n-data-table
        v-if="tab === 'cards'"
        :columns="cardColumns"
        :data="cards"
        :loading="loading"
        :pagination="false"
        :bordered="false"
        size="small"
      />
      <n-data-table
        v-else
        :columns="ticketColumns"
        :data="tickets"
        :loading="loading"
        :pagination="false"
        :bordered="false"
        size="small"
      />
    </n-card>

    <n-modal v-model:show="rechargeVisible" preset="card" title="储值卡充值" style="width: 420px">
      <n-form label-placement="left" label-width="90">
        <n-form-item label="卡号">
          <n-input :value="currentCard?.cardNo" disabled />
        </n-form-item>
        <n-form-item label="持有人">
          <n-input :value="currentCard?.playerName || '-'" disabled />
        </n-form-item>
        <n-form-item label="充值金额">
          <n-input-number v-model:value="amount" :min="1" :max="9999" :precision="0" style="width: 180px">
            <template #suffix>元</template>
          </n-input-number>
        </n-form-item>
      </n-form>
      <template #footer>
        <n-space justify="end">
          <n-button @click="rechargeVisible = false">取消</n-button>
          <n-button type="primary" :loading="saving" @click="submitRecharge">确认充值</n-button>
        </n-space>
      </template>
    </n-modal>
  </div>
</template>

<script lang="ts" setup>
  import { h, onMounted, ref } from 'vue';
  import { NButton, useMessage } from 'naive-ui';
  import type { DataTableColumns } from 'naive-ui';
  import {
    getMetroCards,
    getMetroTickets,
    rechargeMetroCard,
    type MetroCardItem,
    type MetroTicketItem,
  } from '@/api/ticket';

  const message = useMessage();
  const tab = ref<'cards' | 'tickets'>('cards');
  const cards = ref<MetroCardItem[]>([]);
  const tickets = ref<MetroTicketItem[]>([]);
  const loading = ref(false);
  const saving = ref(false);
  const rechargeVisible = ref(false);
  const currentCard = ref<MetroCardItem | null>(null);
  const amount = ref(20);

  function fmtTime(v: string) {
    return v ? new Date(v).toLocaleString('zh-CN', { hour12: false }) : '-';
  }

  const cardColumns: DataTableColumns<MetroCardItem> = [
    { title: '卡号', key: 'cardNo', width: 220 },
    { title: '持有人', key: 'playerName', width: 140, render: (row) => row.playerName || '-' },
    { title: '余额', key: 'balance', width: 110, render: (row) => `${Number(row.balance).toFixed(2)} 元` },
    { title: '押金', key: 'deposit', width: 100, render: (row) => `${Number(row.deposit || 0).toFixed(2)} 元` },
    { title: '最近使用', key: 'lastUsedAt', width: 190, render: (row) => fmtTime(row.lastUsedAt) },
    { title: '开卡时间', key: 'createdAt', width: 190, render: (row) => fmtTime(row.createdAt) },
    {
      title: '操作',
      key: 'actions',
      width: 110,
      render: (row) =>
        h(
          NButton,
          { size: 'small', quaternary: true, type: 'primary', onClick: () => openRecharge(row) },
          { default: () => '充值' }
        ),
    },
  ];

  const ticketColumns: DataTableColumns<MetroTicketItem> = [
    { title: '票号', key: 'ticketNo', width: 220 },
    { title: '持有人', key: 'playerName', width: 140, render: (row) => row.playerName || '-' },
    {
      title: '区间',
      key: 'route',
      render: (row) => `${row.fromStation} → ${row.toStation}`,
    },
    { title: '票价', key: 'fare', width: 100, render: (row) => `${Number(row.fare).toFixed(2)} 元` },
    { title: '状态', key: 'status', width: 100, render: (row) => (row.usedAt ? '已使用' : '已售出') },
    { title: '售出时间', key: 'issuedAt', width: 190, render: (row) => fmtTime(row.issuedAt) },
    { title: '使用时间', key: 'usedAt', width: 190, render: (row) => fmtTime(row.usedAt) },
  ];

  async function load() {
    loading.value = true;
    try {
      if (tab.value === 'cards') {
        const data = await getMetroCards();
        cards.value = data?.cards || [];
      } else {
        const data = await getMetroTickets();
        tickets.value = data?.tickets || [];
      }
    } catch (e: any) {
      message.error(e.message || '加载失败');
    } finally {
      loading.value = false;
    }
  }

  function openRecharge(row: MetroCardItem) {
    currentCard.value = row;
    amount.value = 20;
    rechargeVisible.value = true;
  }

  function submitRecharge() {
    if (!currentCard.value) return;
    if (!Number.isFinite(amount.value) || amount.value <= 0) return message.warning('充值金额必须大于 0');
    saving.value = true;
    rechargeMetroCard(currentCard.value.cardNo, Number(amount.value))
      .then(() => {
        message.success('充值成功');
        rechargeVisible.value = false;
        load();
      })
      .catch((e: any) => message.error(e.message || '充值失败'))
      .finally(() => (saving.value = false));
  }

  onMounted(load);
</script>

<style scoped>
  .mt-4 {
    margin-top: 16px;
  }
</style>
