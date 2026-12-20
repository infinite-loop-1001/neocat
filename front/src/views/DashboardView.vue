<template>
  <section class="workspace-panel">
    <PageHeader title="组织大盘" breadcrumb="Dashboards">
      <span class="status">仅展示我有成员资格的叶子组织</span>
    </PageHeader>

    <div v-if="!leafOrgs.length" class="empty-state">
      我没有可访问的叶子组织大盘。请联系管理员将账号加入某个叶子组织（或其祖先组织）。
    </div>

    <template v-else>
      <div class="table-toolbar">
        <div class="table-toolbar-group">
          <label class="field-label" for="leaf" style="margin: 0">叶子组织</label>
          <select id="leaf" v-model.number="orgId" class="select-field" style="min-width: 180px">
            <option v-for="org in leafOrgs" :key="org.id" :value="org.id">{{ org.name }}</option>
          </select>
          <input v-model="newName" class="field" placeholder="新大盘名称" />
          <button class="btn btn-primary" type="button" @click="create">创建大盘</button>
        </div>
        <span class="muted small mono">大盘仅挂载于叶子组织</span>
      </div>

      <p v-if="error" class="form-error" role="alert">{{ error }}</p>

      <div class="table-frame">
        <table class="data-table">
          <thead>
            <tr>
              <th>大盘名称</th>
              <th class="num" style="width: 120px">卡片数</th>
              <th style="width: 260px; text-align: right">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="board in pagedBoards" :key="board.id">
              <td class="strong">
                <router-link :to="`/dashboards/${board.id}`" style="text-decoration: none">{{ board.name }}</router-link>
              </td>
              <td class="num">{{ countOf(board.id) }}</td>
              <td class="actions">
                <router-link class="btn btn-ghost btn-sm" :to="`/dashboards/${board.id}`">打开大盘</router-link>
                <button class="btn btn-ghost btn-sm" type="button" @click="openRename(board)">重命名</button>
                <button class="btn btn-ghost btn-sm" type="button" @click="openDelete(board)">删除</button>
              </td>
            </tr>
            <tr v-if="!pagedBoards.length">
              <td colspan="3" class="empty">该叶子还没有大盘</td>
            </tr>
          </tbody>
        </table>

        <PaginationBar
          :total="boards.length"
          :page="page"
          :page-size="pageSize"
          unit="个大盘"
          @update:page="page = $event"
          @update:page-size="pageSize = $event"
        />
      </div>
    </template>

    <ConfirmDialog
      :open="Boolean(renameTarget)"
      title="重命名大盘"
      mode="prompt"
      input-label="新大盘名称"
      :initial-value="renameTarget?.name ?? ''"
      confirm-text="保存"
      :busy="dialogBusy"
      :error="dialogError"
      @confirm="submitRename"
      @cancel="renameTarget = null"
    />

    <ConfirmDialog
      :open="Boolean(deleteTarget)"
      title="删除大盘"
      :message="`确定删除大盘「${deleteTarget?.name ?? ''}」及其全部卡片吗？该操作不可撤销。`"
      confirm-text="确认删除"
      danger
      :busy="dialogBusy"
      :error="dialogError"
      @confirm="submitDelete"
      @cancel="deleteTarget = null"
    />
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { api, ApiError } from "../api";
import type { Card, Dashboard, OrgNode } from "../mock/model";
import PageHeader from "../components/PageHeader.vue";
import PaginationBar from "../components/PaginationBar.vue";
import ConfirmDialog from "../components/ConfirmDialog.vue";
import { useToast } from "../composables/useToast";

const toast = useToast();
const boards = ref<Dashboard[]>([]);
const leafOrgs = ref<OrgNode[]>([]);
const cardCounts = ref<Record<number, number>>({});
const orgId = ref<number | null>(null);
const newName = ref("");
const error = ref("");
const page = ref(1);
const pageSize = ref(10);

const renameTarget = ref<Dashboard | null>(null);
const deleteTarget = ref<Dashboard | null>(null);
const dialogBusy = ref(false);
const dialogError = ref("");

const pagedBoards = computed(() => {
  const start = (page.value - 1) * pageSize.value;
  return boards.value.slice(start, start + pageSize.value);
});

function countOf(dashboardId: number): number {
  return cardCounts.value[dashboardId] ?? 0;
}

async function loadBoards() {
  if (orgId.value === null) {
    boards.value = [];
    cardCounts.value = {};
    return;
  }
  const loaded = await api<Dashboard[]>("/dashboards", { query: { orgId: orgId.value } });
  boards.value = loaded;
  page.value = 1;
  const pairs = await Promise.all(
    loaded.map(async (board) => {
      const list = await api<Card[]>("/cards", { query: { dashboardId: board.id } });
      return [board.id, list.length] as const;
    })
  );
  cardCounts.value = Object.fromEntries(pairs);
}

async function load() {
  const allOrgs = await api<OrgNode[]>("/orgs");
  const mine = await api<number[]>("/orgs/mine");
  leafOrgs.value = allOrgs.filter((o) => o.leaf && mine.includes(o.id));
  if (orgId.value === null && leafOrgs.value.length) {
    orgId.value = leafOrgs.value[0].id;
  }
  await loadBoards();
}

async function create() {
  error.value = "";
  if (orgId.value === null) {
    error.value = "请选择叶子组织";
    return;
  }
  if (!newName.value.trim()) {
    error.value = "请输入大盘名称";
    return;
  }
  try {
    await api("/dashboards", { method: "POST", body: { orgId: orgId.value, name: newName.value.trim() } });
    newName.value = "";
    toast.success("大盘已创建");
    await loadBoards();
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "创建失败";
  }
}

function openRename(board: Dashboard) {
  dialogError.value = "";
  renameTarget.value = board;
}

async function submitRename(nextName: string) {
  if (!renameTarget.value || nextName === renameTarget.value.name) {
    renameTarget.value = null;
    return;
  }
  dialogBusy.value = true;
  dialogError.value = "";
  try {
    await api(`/dashboards/${renameTarget.value.id}/rename`, { method: "POST", body: { name: nextName } });
    renameTarget.value = null;
    toast.success("已重命名大盘");
    await loadBoards();
  } catch (e) {
    dialogError.value = e instanceof ApiError ? e.message : "重命名失败";
  } finally {
    dialogBusy.value = false;
  }
}

function openDelete(board: Dashboard) {
  dialogError.value = "";
  deleteTarget.value = board;
}

async function submitDelete() {
  if (!deleteTarget.value) return;
  dialogBusy.value = true;
  dialogError.value = "";
  try {
    await api(`/dashboards/${deleteTarget.value.id}`, { method: "DELETE" });
    deleteTarget.value = null;
    toast.success("已删除大盘");
    await loadBoards();
  } catch (e) {
    dialogError.value = e instanceof ApiError ? e.message : "删除失败";
  } finally {
    dialogBusy.value = false;
  }
}

onMounted(load);
watch(orgId, () => {
  void loadBoards();
});
</script>
