<!--
  ══════════════════════════════════════════════════════
    清 江 铁 路  1 2 3 0 6    QINGJIANG RAILWAY
    版权所有，仿冒必究    All Rights Reserved
  ══════════════════════════════════════════════════════
-->
<template>
  <div>
    <div class="n-layout-page-header">
      <n-card :bordered="false" title="车辆配置">
        登记车组（车底）档案：编号、车型、编组辆数、定员与担当局，作为运营与调度的车辆台账参考。
      </n-card>
    </div>

    <n-card :bordered="false" class="mt-4 proCard">
      <div class="toolbar">
        <n-space>
          <n-select
            v-model:value="statusFilter"
            :options="statusFilterOptions"
            placeholder="按状态筛选"
            clearable
            style="width: 160px"
          />
          <n-select
            v-model:value="typeFilter"
            :options="typeOptions"
            placeholder="按车型筛选"
            clearable
            style="width: 160px"
          />
          <n-input
            v-model:value="keyword"
            placeholder="搜索编号 / 车型 / 线路"
            clearable
            style="width: 240px"
          />
          <n-button quaternary @click="resetFilter">重置</n-button>
        </n-space>
        <n-space>
          <n-button type="primary" @click="openCreate">
            <template #icon>
              <n-icon><PlusOutlined /></n-icon>
            </template>
            新增车组
          </n-button>
        </n-space>
      </div>

      <n-spin :show="loading">
        <n-empty v-if="!loading && filteredVehicles.length === 0" description="暂无车组档案" />
        <n-grid v-else cols="1 2 3 4" responsive="screen" gap="16px">
          <n-gi v-for="row in filteredVehicles" :key="row.id">
            <n-card :bordered="false" class="vehicle-card" size="small">
              <div class="vehicle-card__head">
                <div class="vehicle-card__title">
                  <span class="vehicle-card__code">{{ row.code }}</span>
                  <n-tag size="small" :type="statusMeta[row.status]?.type || 'default'" :bordered="false">
                    {{ statusMeta[row.status]?.label || row.status }}
                  </n-tag>
                </div>
                <div class="vehicle-card__name">{{ row.name }}</div>
              </div>
              <n-divider class="vehicle-card__divider" />
              <div class="vehicle-card__meta">
                <div><span>车型</span><b>{{ row.type }}</b></div>
                <div><span>编组</span><b>{{ row.cars }} 辆</b></div>
                <div><span>定员</span><b>{{ row.seats }} 人</b></div>
                <div><span>担当局</span><b>{{ row.bureauName || '-' }}</b></div>
                <div v-if="row.line"><span>担当线路</span><b>{{ row.line }}</b></div>
                <div v-if="row.remark" class="vehicle-card__remark"><span>备注</span><b>{{ row.remark }}</b></div>
              </div>
              <template #footer>
                <n-space justify="end">
                  <n-button size="small" quaternary type="primary" @click="openEdit(row)">编辑</n-button>
                  <n-button size="small" quaternary type="error" @click="confirmDelete(row)">删除</n-button>
                </n-space>
              </template>
            </n-card>
          </n-gi>
        </n-grid>
      </n-spin>
    </n-card>

    <n-modal
      v-model:show="showModal"
      preset="card"
      :title="isEdit ? '编辑车组' : '新增车组'"
      style="width: 520px"
      :bordered="false"
    >
      <n-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-placement="left"
        label-width="90"
      >
        <n-form-item label="车组编号" path="code">
          <n-input v-model:value="form.code" placeholder="例如：CRH380A-001" maxlength="20" />
        </n-form-item>
        <n-form-item label="车型名称" path="name">
          <n-input v-model:value="form.name" placeholder="例如：复兴号 CR400AF" maxlength="30" />
        </n-form-item>
        <n-form-item label="车型类别">
          <n-select v-model:value="form.type" :options="typeOptions" />
        </n-form-item>
        <n-form-item label="编组辆数">
          <n-input-number v-model:value="form.cars" :min="0" :max="999" :precision="0" style="width: 160px" />
        </n-form-item>
        <n-form-item label="定员人数">
          <n-input-number v-model:value="form.seats" :min="0" :max="99999" :precision="0" style="width: 160px" />
        </n-form-item>
        <n-form-item label="担当局">
          <n-select v-model:value="form.bureauId" :options="bureauOptions" placeholder="可选" clearable filterable />
        </n-form-item>
        <n-form-item label="担当线路">
          <n-input v-model:value="form.line" placeholder="可选，如：沪宁城际" maxlength="40" />
        </n-form-item>
        <n-form-item label="状态">
          <n-select v-model:value="form.status" :options="statusOptions" />
        </n-form-item>
        <n-form-item label="备注">
          <n-input v-model:value="form.remark" type="textarea" placeholder="可选" maxlength="120" />
        </n-form-item>
      </n-form>
      <template #footer>
        <n-space justify="end">
          <n-button @click="showModal = false">取消</n-button>
          <n-button type="primary" :loading="saving" @click="submit">确定</n-button>
        </n-space>
      </template>
    </n-modal>
  </div>
</template>

<script lang="ts" setup>
  import { computed, onMounted, reactive, ref } from 'vue';
  import { NButton, NDivider, NGrid, NGi, NInput, NInputNumber, NModal, NSelect, NSpace, NSpin, NTag, useDialog, useMessage } from 'naive-ui';
  import type { FormInst, FormRules, SelectOption } from 'naive-ui';
  import { PlusOutlined } from '@vicons/antd';
  import {
    createVehicle,
    deleteVehicle,
    getRailwayBureaus,
    getVehicleList,
    updateVehicle,
    type RailwayBureau,
    type VehicleItem,
  } from '@/api/ticket';

  const message = useMessage();
  const dialog = useDialog();

  const loading = ref(false);
  const saving = ref(false);
  const keyword = ref('');
  const statusFilter = ref<string | null>(null);
  const typeFilter = ref<string | null>(null);
  const vehicles = ref<VehicleItem[]>([]);
  const bureaus = ref<RailwayBureau[]>([]);
  const showModal = ref(false);
  const isEdit = ref(false);
  const editingId = ref('');
  const formRef = ref<FormInst | null>(null);

  const typeOptions = [
    { label: '动车组', value: '动车组' },
    { label: '普速列车', value: '普速列车' },
    { label: '地铁列车', value: '地铁列车' },
    { label: '货车', value: '货车' },
  ];

  const statusOptions = [
    { label: '在用', value: 'active' },
    { label: '备用', value: 'standby' },
    { label: '检修', value: 'maintenance' },
    { label: '退役', value: 'retired' },
  ];
  const statusFilterOptions = statusOptions;
  const statusMeta: Record<string, { label: string; type: 'success' | 'warning' | 'error' | 'info' | 'default' }> = {
    active: { label: '在用', type: 'success' },
    standby: { label: '备用', type: 'info' },
    maintenance: { label: '检修', type: 'warning' },
    retired: { label: '退役', type: 'error' },
  };

  const form = reactive({
    code: '',
    name: '',
    type: '动车组',
    cars: 8,
    seats: 576,
    bureauId: null as string | null,
    line: '',
    status: 'active' as VehicleItem['status'],
    remark: '',
  });

  const rules: FormRules = {
    code: [{ required: true, message: '请输入车组编号', trigger: ['blur', 'input'] }],
    name: [{ required: true, message: '请输入车型名称', trigger: ['blur', 'input'] }],
  };

  const bureauOptions = computed<SelectOption[]>(() =>
    bureaus.value.map((b) => ({ label: b.name, value: b.id }))
  );

  const filteredVehicles = computed(() => {
    const kw = keyword.value.trim().toLowerCase();
    return vehicles.value.filter((v) => {
      if (statusFilter.value && v.status !== statusFilter.value) return false;
      if (typeFilter.value && v.type !== typeFilter.value) return false;
      if (!kw) return true;
      return (
        v.code.toLowerCase().includes(kw) ||
        v.name.toLowerCase().includes(kw) ||
        String(v.line || '').toLowerCase().includes(kw)
      );
    });
  });

  async function loadData() {
    loading.value = true;
    try {
      const [vehicleList, bureauList] = await Promise.all([getVehicleList(), getRailwayBureaus()]);
      vehicles.value = (vehicleList as VehicleItem[]) || [];
      bureaus.value = (bureauList as RailwayBureau[]) || [];
    } catch (e: any) {
      message.error(e.message || '车辆列表加载失败');
    } finally {
      loading.value = false;
    }
  }

  function resetFilter() {
    keyword.value = '';
    statusFilter.value = null;
    typeFilter.value = null;
  }

  function resetForm() {
    form.code = '';
    form.name = '';
    form.type = '动车组';
    form.cars = 8;
    form.seats = 576;
    form.bureauId = null;
    form.line = '';
    form.status = 'active';
    form.remark = '';
    editingId.value = '';
    formRef.value?.restoreValidation();
  }

  function openCreate() {
    isEdit.value = false;
    resetForm();
    showModal.value = true;
  }

  function openEdit(row: VehicleItem) {
    isEdit.value = true;
    editingId.value = row.id;
    form.code = row.code;
    form.name = row.name;
    form.type = row.type;
    form.cars = row.cars ?? 0;
    form.seats = row.seats ?? 0;
    form.bureauId = row.bureauId || null;
    form.line = row.line || '';
    form.status = row.status;
    form.remark = row.remark || '';
    formRef.value?.restoreValidation();
    showModal.value = true;
  }

  function submit() {
    formRef.value?.validate(async (errors) => {
      if (errors) return;
      saving.value = true;
      const payload = {
        code: form.code.trim().toUpperCase(),
        name: form.name.trim(),
        type: form.type,
        cars: form.cars ?? 0,
        seats: form.seats ?? 0,
        bureauId: form.bureauId || '',
        line: form.line.trim(),
        status: form.status,
        remark: form.remark.trim(),
      };
      try {
        if (isEdit.value) {
          await updateVehicle(editingId.value, payload as any);
          message.success('车辆更新成功');
        } else {
          await createVehicle(payload as any);
          message.success('车辆新增成功');
        }
        showModal.value = false;
        await loadData();
      } catch (e: any) {
        message.error(e.message || '保存失败');
      } finally {
        saving.value = false;
      }
    });
  }

  function confirmDelete(row: VehicleItem) {
    dialog.warning({
      title: '删除车组',
      content: `确定删除车组「${row.code} ${row.name}」吗？`,
      positiveText: '删除',
      negativeText: '取消',
      onPositiveClick: async () => {
        try {
          await deleteVehicle(row.id);
          message.success('删除成功');
          await loadData();
        } catch (e: any) {
          message.error(e.message || '删除失败');
        }
      },
    });
  }

  onMounted(loadData);
</script>

<style lang="less" scoped>
  .toolbar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    margin-bottom: 16px;
    flex-wrap: wrap;
  }

  .vehicle-card {
    height: 100%;
  }

  .vehicle-card__head {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .vehicle-card__title {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
  }

  .vehicle-card__code {
    font-weight: 700;
    color: #253046;
    font-size: 15px;
  }

  .vehicle-card__name {
    color: #5b6478;
    font-size: 13px;
  }

  .vehicle-card__divider {
    margin: 10px 0;
  }

  .vehicle-card__meta {
    display: flex;
    flex-direction: column;
    gap: 6px;
    font-size: 13px;

    > div {
      display: flex;
      justify-content: space-between;
      gap: 12px;
    }

    span {
      color: #9aa3b2;
      flex-shrink: 0;
    }

    b {
      color: #253046;
      font-weight: 600;
      text-align: right;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }
  }

  .vehicle-card__remark {
    b {
      font-weight: 400;
      color: #5b6478;
    }
  }
</style>
