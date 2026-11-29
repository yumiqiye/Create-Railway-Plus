<!--
  票价管理：票价只按车站中心点坐标自动生成，不提供手填价格，也不手动建站对。
-->
<template>
  <div>
    <div class="n-layout-page-header">
      <n-card :bordered="false" title="票价管理">
        车站通过 <code>/railway admin station &lt;站名&gt; POS1/POS2</code> 划定范围后，系统按两站中心点的方块距离自动生成票价。
        售票时按车次经停顺序累加，例如 A-B-C 的 A→C 票价 = A-B 段价 + B-C 段价。票价只由坐标决定，后台不提供手填价格；两站都缺坐标时不能生成票价。
        席别先取整二等座基准再乘倍率：一等座 = round(round(二等座) × 1.5)，商务座 = round(round(二等座) × 2)，最后四舍五入取整。
      </n-card>
    </div>

    <n-card :bordered="false" class="mt-4" title="模组车站与设备">
      <template #header-extra>
        <n-button size="small" :loading="stationLoading" @click="loadStations">刷新</n-button>
      </template>
      <n-data-table
        :columns="stationColumns"
        :data="stations"
        :loading="stationLoading"
        :pagination="false"
        :bordered="false"
        size="small"
      />
      <p class="hint">闸机与售票机由模组扫描车站范围自动登记；OP 玩家在游戏内空手右键闸机切换类型，潜行右键切换停用/启用。</p>
    </n-card>

    <n-card :bordered="false" class="mt-4" title="票价列表">
      <template #header-extra>
        <n-button size="small" :loading="recalculating" @click="recalculate">按坐标重算全部票价</n-button>
      </template>
      <n-data-table
        :columns="columns"
        :data="fares"
        :loading="loading"
        :pagination="{ pageSize: 12 }"
        :bordered="false"
        size="small"
      />
    </n-card>
  </div>
</template>

<script lang="ts" setup>
  import { computed, h, onMounted, ref } from 'vue';
  import { useMessage } from 'naive-ui';
  import type { DataTableColumns } from 'naive-ui';
  import {
    getRailwayFares,
    getRailwayStations,
    getSettings,
    recalcRailwayFares,
    type RailwayFare,
    type RailwayStationGeo,
  } from '@/api/ticket';

  const message = useMessage();

  const fares = ref<RailwayFare[]>([]);
  const stations = ref<RailwayStationGeo[]>([]);
  const loading = ref(false);
  const stationLoading = ref(false);
  const recalculating = ref(false);
  const currencyLabel = ref('绿宝石');
  const currencyNames: Record<string, string> = {
    emerald: '绿宝石',
    diamond: '钻石',
    gold_ingot: '金锭',
    iron_ingot: '铁锭',
    gold_nugget: '金粒',
  };

  const columns: DataTableColumns<RailwayFare> = [
    { title: '起点站', key: 'fromStationName', width: 160 },
    { title: '终点站', key: 'toStationName', width: 160 },
    { title: '坐标距离', key: 'distance', width: 120, render: (row) => `${row.distance || 0} 格` },
    {
      title: '票价',
      key: 'price',
      width: 140,
      render: (row) => h('b', { style: 'color:#1c8a4b' }, `${row.price} ${currencyLabel.value}`),
    },
    { title: '更新时间', key: 'updatedAt', render: (row) => row.updatedAt || '-' },
  ];

  const stationColumns: DataTableColumns<RailwayStationGeo> = [
    { title: '车站', key: 'name', width: 160 },
    { title: '中心点', key: 'center', width: 180, render: (row) => `${row.x}, ${row.y}, ${row.z}` },
    { title: '维度', key: 'dimension', width: 160 },
    { title: '铁路局', key: 'bureauName', width: 140, render: (row) => row.bureauName || '-' },
    { title: '闸机', key: 'gates', width: 80, render: (row) => `${row.gates?.length || 0} 台` },
    { title: '售票机', key: 'vendors', width: 80, render: (row) => `${row.vendors?.length || 0} 台` },
  ];

  function load() {
    loading.value = true;
    getRailwayFares()
      .then((rows) => (fares.value = rows || []))
      .catch((e: any) => message.error(e.message || '票价加载失败'))
      .finally(() => (loading.value = false));
  }

  function loadStations() {
    stationLoading.value = true;
    getRailwayStations()
      .then((rows) => (stations.value = rows || []))
      .catch((e: any) => message.error(e.message || '车站加载失败'))
      .finally(() => (stationLoading.value = false));
  }

  function recalculate() {
    recalculating.value = true;
    recalcRailwayFares()
      .then((res) => {
        message.success(`已按坐标重算 ${res?.recalculated || 0} 条票价`);
        load();
      })
      .catch((e: any) => message.error(e.message || '重算失败'))
      .finally(() => (recalculating.value = false));
  }

  onMounted(() => {
    load();
    loadStations();
    getSettings()
      .then((s: any) => {
        currencyLabel.value = currencyNames[s?.railwayCurrency || 'emerald'] || s?.railwayCurrency || '绿宝石';
      })
      .catch(() => {});
  });
</script>

<style scoped>
  .hint {
    color: #7b8798;
    font-size: 13px;
    margin-top: 10px;
  }
  .mt-4 {
    margin-top: 16px;
  }
</style>
