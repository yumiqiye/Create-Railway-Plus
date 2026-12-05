<!--
  ══════════════════════════════════════════════════════
    清 江 铁 路  1 2 3 0 6    QINGJIANG RAILWAY
  ══════════════════════════════════════════════════════
-->
<template>
  <div>
    <div class="n-layout-page-header">
      <n-card :bordered="false" title="配置向导">
        按顺序完成站点品牌、计价参数与基础数据初始化；可随时跳过，后续在「系统设置」与各管理页调整。
      </n-card>
    </div>

    <n-card :bordered="false" class="mt-4">
      <n-steps :current="current" :size="'small'" :finish-status="'success'">
        <n-step title="就绪概览" description="检查当前规模与配置" />
        <n-step title="品牌与公告" description="站点名称与首页公告" />
        <n-step title="计价与票务" description="货币、票价与开检时间" />
        <n-step title="基础数据" description="城市、车站、车次录入" />
        <n-step title="账号与完成" description="工作人员账号与收尾" />
      </n-steps>
    </n-card>

    <!-- 步骤 1：就绪概览 -->
    <n-card v-if="current === 0" :bordered="false" class="mt-4">
      <n-grid :cols="4" :x-gap="16" :y-gap="16" responsive="screen" item-responsive>
        <n-gi span="4 s:2 m:1">
          <n-statistic label="开通城市" :value="stats.cityCount" />
        </n-gi>
        <n-gi span="4 s:2 m:1">
          <n-statistic label="车站总数" :value="stats.stationCount" />
        </n-gi>
        <n-gi span="4 s:2 m:1">
          <n-statistic label="在售车次" :value="stats.trainCount" />
        </n-gi>
        <n-gi span="4 s:2 m:1">
          <n-statistic label="累计订单" :value="stats.orderCount" />
        </n-gi>
      </n-grid>

      <n-divider style="margin: 18px 0" />

      <n-space vertical>
        <n-alert v-if="firstRun" type="info" :bordered="false">
          这是首次进入后台。建议先完成右侧品牌与计价设置，再录入城市、车站和车次，最后完善工作人员账号。
        </n-alert>
        <n-list bordered>
          <n-list-item>
            <n-space align="center" justify="space-between" style="width: 100%">
              <span>站点名称{{ settings.siteName && settings.siteName !== '清江铁路12306' ? '已自定义' : '（仍为默认）' }}</span>
              <n-tag :type="brandDone ? 'success' : 'warning'">{{ brandDone ? '已配置' : '待完善' }}</n-tag>
            </n-space>
          </n-list-item>
          <n-list-item>
            <n-space align="center" justify="space-between" style="width: 100%">
              <span>车次与票额</span>
              <n-tag :type="stats.trainCount > 0 ? 'success' : 'warning'">
                {{ stats.trainCount > 0 ? `已有 ${stats.trainCount} 趟` : '尚未录入' }}
              </n-tag>
            </n-space>
          </n-list-item>
          <n-list-item>
            <n-space align="center" justify="space-between" style="width: 100%">
              <span>后台工作人员账号</span>
              <n-tag :type="accounts.length > 1 ? 'success' : 'warning'">
                {{ accounts.length }} 个账号
              </n-tag>
            </n-space>
          </n-list-item>
        </n-list>
      </n-space>
    </n-card>

    <!-- 步骤 2：品牌与公告 -->
    <n-card v-if="current === 1" :bordered="false" class="mt-4">
      <n-form label-placement="left" label-width="130" style="max-width: 720px">
        <n-form-item label="系统名称">
          <n-input v-model:value="form.siteName" maxlength="30" show-count placeholder="如：清江铁路12306" />
        </n-form-item>
        <n-form-item label="副标题">
          <n-input v-model:value="form.subtitle" maxlength="30" show-count placeholder="如：网上购票系统" />
        </n-form-item>
        <n-form-item label="铁路系统名称">
          <n-input v-model:value="form.systemName" maxlength="40" placeholder="如：清江铁路" />
          <span class="hint">同步显示在售票机页头与网页端</span>
        </n-form-item>
        <n-form-item label="默认铁路局">
          <n-input v-model:value="form.railwayBureau" maxlength="40" placeholder="如：清江铁路" />
        </n-form-item>
        <n-form-item label="客服电话">
          <n-input v-model:value="form.servicePhone" maxlength="20" placeholder="如：12306" style="width: 220px" />
        </n-form-item>
        <n-form-item label="首页公告">
          <n-input
            v-model:value="form.announcement"
            type="textarea"
            :rows="3"
            maxlength="200"
            show-count
            placeholder="显示在前台购票页顶部的公告"
          />
        </n-form-item>
        <n-form-item label="启用公告">
          <n-switch v-model:value="form.announcementEnabled" />
        </n-form-item>
      </n-form>
    </n-card>

    <!-- 步骤 3：计价与票务 -->
    <n-card v-if="current === 2" :bordered="false" class="mt-4">
      <n-form label-placement="left" label-width="130" style="max-width: 720px">
        <n-form-item label="计价单位">
          <n-select v-model:value="form.railwayCurrency" :options="currencyOptions" style="width: 220px" />
          <span class="hint">游戏内实际扣款物品在模组配置 toml 中调整</span>
        </n-form-item>
        <n-form-item label="每格票价系数">
          <n-input-number v-model:value="form.farePerBlock" :min="0.001" :max="10" :step="0.01" :precision="3" style="width: 180px" />
          <span class="hint">票价 = 车站中心距离（格）× 系数</span>
        </n-form-item>
        <n-space :size="16">
          <n-form-item label="最低票价">
            <n-input-number v-model:value="form.minFare" :min="1" :max="64" :precision="0" style="width: 150px" />
          </n-form-item>
          <n-form-item label="最高票价">
            <n-input-number v-model:value="form.maxFare" :min="1" :max="999" :precision="0" style="width: 150px" />
          </n-form-item>
        </n-space>
        <n-space :size="16">
          <n-form-item label="开检提前分钟">
            <n-input-number v-model:value="form.checkinMinutes" :min="5" :max="120" :precision="0" style="width: 150px" />
          </n-form-item>
          <n-form-item label="单笔乘客数">
            <n-input-number v-model:value="form.maxPassengersPerOrder" :min="1" :max="20" :precision="0" style="width: 150px" />
          </n-form-item>
          <n-form-item label="预售天数">
            <n-input-number v-model:value="form.presaleDays" :min="1" :max="90" :precision="0" style="width: 150px" />
          </n-form-item>
        </n-space>
      </n-form>
    </n-card>

    <!-- 步骤 4：基础数据 -->
    <n-card v-if="current === 3" :bordered="false" class="mt-4">
      <n-alert type="info" :bordered="false">
        录入顺序：先建城市，再建车站并归属城市，最后添加车次与票额。下面按钮会跳转到对应管理页，完成后返回本向导继续。
      </n-alert>
      <n-space class="mt-4" :size="12" wrap>
        <n-button type="primary" ghost @click="goPage('ticket_cities')">城市管理（{{ stats.cityCount }}）</n-button>
        <n-button type="primary" ghost @click="goPage('ticket_stations')">车站管理（{{ stats.stationCount }}）</n-button>
        <n-button type="primary" ghost @click="goPage('ticket_trains')">车次管理（{{ stats.trainCount }}）</n-button>
        <n-button quaternary @click="reloadStats">刷新数量</n-button>
      </n-space>
    </n-card>

    <!-- 步骤 5：账号与完成 -->
    <n-card v-if="current === 4" :bordered="false" class="mt-4">
      <n-alert type="warning" :bordered="false">
        默认管理员密码为 123456，上线前请在「系统设置 → 后台账号管理」中修改，并按角色添加购票员、检票员账号。
      </n-alert>
      <n-data-table
        class="mt-4"
        :columns="accountColumns"
        :data="accounts"
        :row-key="(row: AccountItem) => row.id"
        :pagination="false"
        :bordered="false"
        :single-line="false"
      />
      <n-space class="mt-4">
        <n-button type="primary" @click="goPage('ticket_settings')">前往系统设置 / 账号管理</n-button>
        <n-button type="primary" ghost @click="goPage('ticket_overview')">查看运营总览</n-button>
      </n-space>
    </n-card>

    <!-- 底部操作栏 -->
    <n-card :bordered="false" class="mt-4">
      <n-space justify="end">
        <n-button :disabled="current === 0" @click="prev">上一步</n-button>
        <n-button v-if="current === 1" type="primary" :loading="savingBrand" @click="saveBrand">保存品牌设置</n-button>
        <n-button v-if="current === 2" type="primary" :loading="savingFare" @click="saveFare">保存计价设置</n-button>
        <n-button v-if="current < 4" type="primary" @click="next">下一步</n-button>
        <n-button v-else type="primary" @click="goPage('ticket_overview')">完成，去总览</n-button>
      </n-space>
    </n-card>
  </div>
</template>

<script lang="ts" setup>
  import { h, onMounted, reactive, ref } from 'vue';
  import { NTag, useMessage } from 'naive-ui';
  import type { DataTableColumns } from 'naive-ui';
  import { useRouter } from 'vue-router';
  import {
    getAccountList,
    getSettings,
    getStats,
    updateSettings,
    type AccountItem,
    type SettingsItem,
    type StatsResult,
  } from '@/api/ticket';

  const message = useMessage();
  const router = useRouter();

  const current = ref(0);
  const savingBrand = ref(false);
  const savingFare = ref(false);
  const firstRun = ref(false);

  const currencyOptions = [
    { label: '绿宝石（emerald）', value: 'emerald' },
    { label: '钻石（diamond）', value: 'diamond' },
    { label: '金锭（gold_ingot）', value: 'gold_ingot' },
    { label: '铁锭（iron_ingot）', value: 'iron_ingot' },
  ];

  const stats = reactive<StatsResult>({
    date: '',
    cityCount: 0,
    stationCount: 0,
    trainCount: 0,
    orderCount: 0,
    paidOrderCount: 0,
    todayOrderCount: 0,
    ticketCount: 0,
    todayTicketCount: 0,
    revenue: 0,
    todayRevenue: 0,
    quota: { seats: 0, sold: 0, remaining: 0, utilization: 0 },
    seatTypes: [],
    trainQuotas: [],
    recentOrders: [],
  });

  const settings = reactive<SettingsItem>({
    siteName: '',
    subtitle: '',
    announcement: '',
    maxPassengersPerOrder: 5,
    presaleDays: 30,
    refundEnabled: true,
    servicePhone: '12306',
    refundRules: [],
    changeFeeRate: 0.05,
    childDiscount: 0.5,
    checkinMinutes: 30,
    entryWelcomeText: '',
    exitWelcomeText: '',
  });

  const form = reactive<Partial<SettingsItem>>({
    siteName: '清江铁路12306',
    subtitle: '网上购票系统',
    announcement: '',
    servicePhone: '12306',
    systemName: '清江铁路',
    railwayBureau: '清江铁路',
    announcementEnabled: true,
    railwayCurrency: 'emerald',
    farePerBlock: 0.02,
    minFare: 1,
    maxFare: 64,
    checkinMinutes: 30,
    maxPassengersPerOrder: 5,
    presaleDays: 30,
  });

  const accounts = ref<AccountItem[]>([]);

  const brandDone = ref(false);

  async function reloadStats() {
    try {
      const data = (await getStats()) as StatsResult;
      Object.assign(stats, data);
    } catch (e: any) {
      message.error(e.message || '统计加载失败');
    }
  }

  async function loadSettings() {
    try {
      const data = (await getSettings()) as SettingsItem;
      Object.assign(settings, data);
      Object.assign(form, {
        siteName: data.siteName || form.siteName,
        subtitle: data.subtitle || form.subtitle,
        announcement: data.announcement || '',
        servicePhone: data.servicePhone || form.servicePhone,
        systemName: data.systemName || form.systemName,
        railwayBureau: data.railwayBureau || form.railwayBureau,
        announcementEnabled: data.announcementEnabled !== false,
        railwayCurrency: data.railwayCurrency || form.railwayCurrency,
        farePerBlock: Number(data.farePerBlock ?? form.farePerBlock),
        minFare: Number(data.minFare ?? form.minFare),
        maxFare: Number(data.maxFare ?? form.maxFare),
        checkinMinutes: Number(data.checkinMinutes ?? form.checkinMinutes),
        maxPassengersPerOrder: Number(data.maxPassengersPerOrder ?? form.maxPassengersPerOrder),
        presaleDays: Number(data.presaleDays ?? form.presaleDays),
      });
      brandDone.value = Boolean(data.siteName && data.siteName !== '清江铁路12306');
      firstRun.value = stats.trainCount === 0 && stats.orderCount === 0;
    } catch (e: any) {
      message.error(e.message || '设置加载失败');
    }
  }

  async function loadAccounts() {
    try {
      accounts.value = ((await getAccountList()) as AccountItem[]) || [];
    } catch (e: any) {
      message.error(e.message || '账号列表加载失败');
    }
  }

  async function saveBrand() {
    savingBrand.value = true;
    try {
      await updateSettings({
        siteName: form.siteName,
        subtitle: form.subtitle,
        systemName: form.systemName,
        railwayBureau: form.railwayBureau,
        servicePhone: form.servicePhone,
        announcement: form.announcement,
        announcementEnabled: form.announcementEnabled,
      });
      brandDone.value = true;
      message.success('品牌设置已保存');
    } catch (e: any) {
      message.error(e.message || '保存失败');
    } finally {
      savingBrand.value = false;
    }
  }

  async function saveFare() {
    savingFare.value = true;
    try {
      await updateSettings({
        railwayCurrency: form.railwayCurrency,
        farePerBlock: form.farePerBlock,
        minFare: form.minFare,
        maxFare: form.maxFare,
        checkinMinutes: form.checkinMinutes,
        maxPassengersPerOrder: form.maxPassengersPerOrder,
        presaleDays: form.presaleDays,
      });
      message.success('计价设置已保存');
    } catch (e: any) {
      message.error(e.message || '保存失败');
    } finally {
      savingFare.value = false;
    }
  }

  function prev() {
    if (current.value > 0) current.value -= 1;
  }

  function next() {
    if (current.value < 4) current.value += 1;
  }

  function goPage(name: string) {
    router.push({ name });
  }

  const roleText: Record<string, string> = { admin: '管理员', operator: '购票员', inspector: '检票员' };

  const accountColumns: DataTableColumns<AccountItem> = [
    { title: '用户名', key: 'username', width: 120, render: (row) => h('span', { style: 'font-weight:600;color:#1b64c4' }, row.username) },
    { title: '姓名', key: 'name', width: 100 },
    {
      title: '角色',
      key: 'role',
      width: 110,
      render: (row) =>
        h(NTag, { size: 'small', type: row.role === 'admin' ? 'success' : row.role === 'inspector' ? 'warning' : 'info' }, {
          default: () => roleText[row.role] || row.role,
        }),
    },
    {
      title: '状态',
      key: 'enabled',
      width: 80,
      render: (row) =>
        h(NTag, { size: 'small', type: row.enabled ? 'success' : 'default', bordered: false }, {
          default: () => (row.enabled ? '启用' : '停用'),
        }),
    },
  ];

  onMounted(() => {
    reloadStats().then(loadSettings);
    loadAccounts();
  });
</script>

<style lang="less" scoped>
  .hint {
    margin-left: 8px;
    color: #9aa3b2;
    font-size: 12px;
  }
  .mt-4 {
    margin-top: 16px;
  }
</style>
