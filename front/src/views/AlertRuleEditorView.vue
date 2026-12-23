<template>
  <section class="workspace-panel full-width-panel">
    <PageHeader
      :title="editingRuleId === null ? '新建告警规则' : `编辑告警规则 #${editingRuleId}`"
      breadcrumb="Alerts / Rule Editor"
    >
      <router-link class="btn btn-ghost" to="/alerts">← 返回规则列表</router-link>
    </PageHeader>

    <div class="alert-editor-layout">
      <!-- Left 60%: Spacious Configuration Form -->
      <div class="alert-form">
        <div class="form-grid-2">
          <div class="form-field">
            <label class="field-label" for="rule-name">规则名称</label>
            <input id="rule-name" v-model="draft.name" class="field" placeholder="例如 订单失败率告警" />
          </div>

          <div class="form-field">
            <label class="field-label" for="scope">作用范围</label>
            <select id="scope" v-model="draft.scope" class="select-field">
              <option value="SERVICE">服务告警（任意登录用户可配）</option>
              <option value="ORGANIZATION">组织告警（仅叶子有效成员）</option>
            </select>
          </div>

          <template v-if="draft.scope === 'ORGANIZATION'">
            <div class="form-field">
              <label class="field-label" for="org">叶子组织</label>
              <select id="org" v-model.number="draft.orgId" class="select-field">
                <option v-for="org in leafOrgs" :key="org.id" :value="org.id">{{ org.name }}</option>
              </select>
            </div>

            <div class="form-field">
              <label class="field-label" for="org-target">组织告警目标</label>
              <select id="org-target" v-model="selectedOrgTargetKey" class="select-field">
                <option v-if="!orgTargets.length" value="">该叶子大盘暂无可选目标</option>
                <option v-for="target in orgTargets" :key="orgTargetKey(target)" :value="orgTargetKey(target)">
                  {{ orgTargetLabel(target) }}
                </option>
              </select>
            </div>
          </template>

          <template v-else>
            <div class="form-field">
              <label class="field-label" for="service">目标服务</label>
              <select id="service" v-model="draft.service" class="select-field">
                <option v-for="s in serviceOptions" :key="s" :value="s">{{ s }}</option>
              </select>
            </div>

            <div class="form-field">
              <label class="field-label" for="report-kind">报表类型</label>
              <select id="report-kind" v-model="draft.reportKind" class="select-field">
                <option value="TRANSACTION">TRANSACTION</option>
                <option value="EVENT">EVENT</option>
                <option value="PROBLEM">PROBLEM</option>
                <option value="METRIC">METRIC</option>
                <option value="HEARTBEAT">Host</option>
              </select>
            </div>

            <div class="form-field">
              <label class="field-label" for="target-type">指标分类（Type）</label>
              <input id="target-type" v-model="draft.targetType" class="field mono" placeholder="例如 URL / SQL" />
            </div>

            <div class="form-field">
              <label class="field-label" for="target-name">名称（Name）</label>
              <input id="target-name" v-model="draft.targetName" class="field mono" placeholder="例如 POST /orders" />
            </div>
          </template>

          <div class="form-field">
            <label class="field-label" for="combinator">条件连接符</label>
            <select id="combinator" v-model="draft.combinator" class="select-field">
              <option value="AND">AND（每点全部满足）</option>
              <option value="OR">OR（每点任一满足）</option>
            </select>
          </div>

          <div class="form-field">
            <label class="field-label" for="window">连续点数 X</label>
            <input id="window" v-model.number="draft.windowPoints" class="field num" type="number" min="1" max="1440" />
          </div>

          <div class="form-field is-full">
            <label class="field-label">比较条件</label>
            <div v-for="(cond, idx) in draft.conditions" :key="idx" class="threshold-row">
              <input v-model="cond.stat" class="field mono" placeholder="FAILURE_RATE / HITS / TP99" />
              <select v-model="cond.comparator" class="select-field">
                <option value="GT">大于</option>
                <option value="GTE">大于等于</option>
                <option value="LT">小于</option>
                <option value="LTE">小于等于</option>
                <option value="EQ">等于</option>
                <option value="NEQ">不等于</option>
              </select>
              <input v-model.number="cond.threshold" class="field num" type="number" step="0.01" />
              <button
                v-if="draft.conditions.length > 1"
                class="btn btn-ghost btn-sm"
                type="button"
                @click="removeCondition(idx)"
              >移除</button>
            </div>
            <div>
              <button class="btn btn-ghost btn-sm" type="button" @click="addCondition">+ 新增条件</button>
            </div>
          </div>

          <div class="form-field is-full">
            <label class="field-label" for="recipients">收件人账号（逗号分隔）</label>
            <input id="recipients" v-model="recipientsText" class="field mono" placeholder="例如 alice, bob" />
          </div>

          <div class="form-field is-full">
            <label class="field-label" for="channels">通知通道</label>
            <div id="channels" class="channel-row">
              <label v-for="channel in channelOptions" :key="channel.value" class="channel-item">
                <input
                  type="checkbox"
                  :value="channel.value"
                  :checked="draft.channels.includes(channel.value)"
                  :disabled="!channel.available"
                  @change="toggleChannel(channel.value)"
                />
                <span :class="{ disabled: !channel.available }">{{ channel.label }}</span>
                <span v-if="!channel.available" class="status">未配置</span>
              </label>
            </div>
          </div>
        </div>

        <p v-if="message" class="form-success" role="status">{{ message }}</p>
        <p v-if="error" class="form-error" role="alert">{{ error }}</p>

        <div class="alert-actions">
          <button class="btn btn-ghost" type="button" @click="preview">运行试算预览</button>
          <button class="btn btn-primary" type="button" @click="save">
            {{ editingRuleId === null ? "保存（默认关闭）" : "更新并关闭规则" }}
          </button>
        </div>
      </div>

      <!-- Right 40%: Live Dry-Run Preview Panel -->
      <section class="preview-panel" :class="previewResult ? previewClass : ''">
        <header class="panel-head" style="border-bottom-width: 1px; padding-bottom: var(--space-2)">
          <h3>试算预览（Dry-Run）</h3>
          <span
            v-if="previewResult"
            class="status"
            :class="previewResult.result === 'TRIGGER' ? 'danger' : previewResult.result === 'INSUFFICIENT_DATA' ? 'warn' : 'success'"
          >
            {{ previewLabel }}
          </span>
          <span v-else class="status">待试算</span>
        </header>

        <p class="hint">
          试算仅评估当前配置下的最近分钟点，不发送通知、不保存历史、不改变规则启停状态。
        </p>

        <template v-if="previewResult">
          <table class="data-table compact">
            <thead>
              <tr>
                <th>分钟点</th>
                <th>评估结果</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="point in previewResult.points" :key="point.minute">
                <td class="mono">{{ formatTime(point.minute) }}</td>
                <td>
                  <span v-if="!point.known" class="status danger">
                    数据不足{{ point.missingStat ? `（缺 ${point.missingStat}）` : "" }}
                  </span>
                  <span v-else-if="point.satisfied" class="status success">满足条件</span>
                  <span v-else class="status">不满足</span>
                </td>
              </tr>
            </tbody>
          </table>
        </template>
        <div v-else class="empty-state">
          点击左侧「运行试算预览」，查看连续 {{ draft.windowPoints }} 分钟点的实时评估结果。
        </div>
      </section>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { api, ApiError } from "../api";
import type { AlertableTarget, AlertChannelOption, AlertConditionModel, AlertRule, OrgNode } from "../mock/model";
import PageHeader from "../components/PageHeader.vue";
import { useToast } from "../composables/useToast";

const props = defineProps<{ id?: string }>();
const route = useRoute();
const router = useRouter();
const toast = useToast();

interface PreviewResult {
  result: string;
  points: { minute: number; known: boolean; satisfied: boolean; missingStat?: string | null }[];
}

const CHANNEL_LABELS: Record<string, string> = {
  EMAIL: "邮件",
  DINGTALK: "钉钉",
  FEISHU: "飞书",
  TELEGRAM: "Telegram",
};

const editingRuleId = computed(() => {
  const raw = props.id ?? (route.params.id as string | undefined);
  if (!raw) return null;
  const n = Number(raw);
  return Number.isFinite(n) && n > 0 ? n : null;
});

const services = ref<{ name: string }[]>([]);
const leafOrgs = ref<OrgNode[]>([]);
const orgTargets = ref<AlertableTarget[]>([]);
const selectedOrgTargetKey = ref("");
const previewResult = ref<PreviewResult | null>(null);
const message = ref("");
const error = ref("");
const recipientsText = ref("");

const draft = ref({
  name: "",
  description: "",
  scope: "SERVICE" as "SERVICE" | "ORGANIZATION",
  orgId: null as number | null,
  service: "",
  reportKind: "TRANSACTION",
  targetType: "URL",
  targetName: "POST /orders",
  combinator: "AND" as "AND" | "OR",
  windowPoints: 3,
  conditions: [{ stat: "FAILURE_RATE", comparator: "GT", threshold: 0.05 }] as AlertConditionModel[],
  channels: [] as string[],
});

const channelOptions = ref([
  { value: "EMAIL", label: "邮件", available: false },
  { value: "DINGTALK", label: "钉钉", available: false },
  { value: "FEISHU", label: "飞书", available: false },
  { value: "TELEGRAM", label: "Telegram", available: false },
]);

const serviceOptions = computed(() => {
  const names = services.value.map((s) => s.name);
  if (draft.value.service && !names.includes(draft.value.service)) {
    return [draft.value.service, ...names];
  }
  return names;
});

const previewLabel = computed(() => {
  switch (previewResult.value?.result) {
    case "TRIGGER": return "当前会触发";
    case "NO_TRIGGER": return "当前不会触发";
    case "INSUFFICIENT_DATA": return "数据不足";
    default: return "";
  }
});

const previewClass = computed(() => {
  switch (previewResult.value?.result) {
    case "TRIGGER": return "is-trigger";
    case "INSUFFICIENT_DATA": return "is-insufficient";
    default: return "is-clear";
  }
});

function orgTargetKey(target: AlertableTarget): string {
  return [
    target.kind,
    target.cardId,
    target.service,
    target.targetKind,
    target.targetType,
    target.targetName,
    (target.stats ?? []).join(","),
  ].join("|");
}

function orgTargetLabel(target: AlertableTarget): string {
  const prefix = target.kind === "CARD_RESULT" ? `卡片 #${target.cardId}` : "原始统计项";
  const stats = (target.stats ?? []).length ? ` [${target.stats.join(", ")}]` : "";
  const kindLabel = target.targetKind === "HEARTBEAT" ? "Host" : target.targetKind;
  return `${prefix} · ${target.service} · ${kindLabel} · ${target.targetType} ${target.targetName}${stats}`;
}

function formatTime(ms: number): string {
  return new Date(ms).toLocaleString("zh-CN", { hour12: false });
}

function toggleChannel(value: string) {
  draft.value.channels = draft.value.channels.includes(value)
    ? draft.value.channels.filter((c) => c !== value)
    : [...draft.value.channels, value];
}

function addCondition() {
  draft.value.conditions.push({ stat: "HITS", comparator: "GT", threshold: 0 });
}

function removeCondition(index: number) {
  if (draft.value.conditions.length > 1) draft.value.conditions.splice(index, 1);
}

function parseRecipients(): string[] {
  return Array.from(
    new Set(
      recipientsText.value
        .split(/[\s,，]+/)
        .map((s) => s.trim())
        .filter(Boolean)
    )
  );
}

function buildPayload() {
  const selectedOrgTarget = draft.value.scope === "ORGANIZATION"
    ? orgTargets.value.find((t) => orgTargetKey(t) === selectedOrgTargetKey.value) ?? null
    : null;

  const target = draft.value.scope === "ORGANIZATION" && selectedOrgTarget
    ? {
        kind: selectedOrgTarget.kind === "CARD_RESULT" ? "CARD_RESULT" : "RAW_METRIC",
        cardId: selectedOrgTarget.kind === "CARD_RESULT" ? selectedOrgTarget.cardId : 0,
        service: selectedOrgTarget.service,
        reportKind: selectedOrgTarget.targetKind,
        type: selectedOrgTarget.targetType,
        name: selectedOrgTarget.targetName,
        formulaStats: selectedOrgTarget.stats ?? [],
      }
    : {
        kind: "RAW_METRIC",
        cardId: 0,
        service: draft.value.service,
        reportKind: draft.value.reportKind,
        type: draft.value.targetType.trim(),
        name: draft.value.targetName.trim(),
        formulaStats: [],
      };

  const firstStat = draft.value.conditions[0]?.stat ?? "HITS";
  const name = draft.value.name.trim() || `${target.service || "规则"} ${firstStat}`;

  return {
    scope: draft.value.scope,
    orgId: draft.value.scope === "ORGANIZATION" ? draft.value.orgId : null,
    name,
    description: draft.value.description,
    target,
    combinator: draft.value.combinator,
    windowPoints: draft.value.windowPoints,
    conditions: draft.value.conditions.map((c) => ({
      stat: c.stat.trim(),
      comparator: c.comparator,
      threshold: c.threshold,
    })),
    recipients: parseRecipients(),
    channels: draft.value.channels,
  };
}

async function loadOrgTargets(orgId: number | null, preferCardId?: number) {
  if (orgId === null) {
    orgTargets.value = [];
    selectedOrgTargetKey.value = "";
    return;
  }
  try {
    const loaded = await api<AlertableTarget[]>("/dashboards/targets", { query: { orgId } });
    orgTargets.value = loaded;
    if (preferCardId) {
      const matched = loaded.find((t) => t.kind === "CARD_RESULT" && t.cardId === preferCardId);
      if (matched) {
        selectedOrgTargetKey.value = orgTargetKey(matched);
        if (matched.stats?.length && draft.value.conditions.length === 1) {
          draft.value.conditions[0].stat = matched.stats[0];
        }
        return;
      }
    }
    if (!loaded.some((t) => orgTargetKey(t) === selectedOrgTargetKey.value)) {
      selectedOrgTargetKey.value = loaded.length ? orgTargetKey(loaded[0]) : "";
    }
  } catch {
    orgTargets.value = [];
    selectedOrgTargetKey.value = "";
  }
}

async function load() {
  const [loadedRules, loadedServices, allOrgs, mine, me, channels] = await Promise.all([
    editingRuleId.value !== null ? api<AlertRule[]>("/alerts") : Promise.resolve([] as AlertRule[]),
    api<{ name: string }[]>("/services"),
    api<OrgNode[]>("/orgs"),
    api<number[]>("/orgs/mine"),
    api<{ userAccount: string }>("/me"),
    api<AlertChannelOption[]>("/alerts/channels"),
  ]);
  services.value = loadedServices;
  leafOrgs.value = allOrgs.filter((o) => o.leaf && mine.includes(o.id));
  channelOptions.value = channels.map((c) => ({
    value: c.channel,
    label: CHANNEL_LABELS[c.channel] ?? c.channel,
    available: c.available,
  }));

  if (editingRuleId.value !== null) {
    const rule = loadedRules.find((r) => r.id === editingRuleId.value);
    if (!rule) {
      error.value = `未找到规则 #${editingRuleId.value}`;
      return;
    }
    draft.value = {
      name: rule.name,
      description: rule.description ?? "",
      scope: rule.scope,
      orgId: rule.orgId,
      service: rule.target?.service ?? loadedServices[0]?.name ?? "",
      reportKind: rule.target?.reportKind ?? "TRANSACTION",
      targetType: rule.target?.type ?? "",
      targetName: rule.target?.name ?? "",
      combinator: rule.combinator,
      windowPoints: rule.windowPoints,
      conditions: rule.conditions.length
        ? rule.conditions.map((c) => ({ ...c }))
        : [{ stat: "HITS", comparator: "GT", threshold: 0 }],
      channels: [...rule.channels],
    };
    recipientsText.value = rule.recipients.join(", ");
    if (rule.scope === "ORGANIZATION" && rule.orgId !== null) {
      await loadOrgTargets(rule.orgId, rule.target?.kind === "CARD_RESULT" ? rule.target.cardId : undefined);
    }
  } else {
    recipientsText.value = me.userAccount;
    if (!draft.value.service && loadedServices.length) draft.value.service = loadedServices[0].name;
    if (draft.value.orgId === null && leafOrgs.value.length) draft.value.orgId = leafOrgs.value[0].id;
    const firstAvailable = channels.find((c) => c.available);
    if (firstAvailable && !draft.value.channels.length) draft.value.channels = [firstAvailable.channel];
    if (route.query.cardId) {
      draft.value.scope = "ORGANIZATION";
      if (route.query.orgId && !Number.isNaN(Number(route.query.orgId))) {
        draft.value.orgId = Number(route.query.orgId);
      }
      message.value = "已从卡片带入目标与组织，请确认条件、窗口与收件人后保存。";
      await loadOrgTargets(draft.value.orgId, Number(route.query.cardId));
    }
  }
}

async function preview() {
  error.value = "";
  message.value = "";
  try {
    previewResult.value = await api<PreviewResult>("/alerts/preview", {
      method: "POST",
      body: buildPayload(),
    });
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "试算失败";
  }
}

async function save() {
  error.value = "";
  message.value = "";
  try {
    const payload = buildPayload();
    if (editingRuleId.value === null) {
      await api("/alerts", { method: "POST", body: payload });
      toast.success("告警规则已保存（默认关闭）");
    } else {
      await api(`/alerts/${editingRuleId.value}`, { method: "POST", body: payload });
      toast.success("规则已更新并自动关闭");
    }
    await router.push("/alerts");
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "保存失败";
  }
}

watch(
  () => [draft.value.scope, draft.value.orgId] as const,
  ([scope, orgId]) => {
    if (scope === "ORGANIZATION" && orgId !== null) void loadOrgTargets(orgId);
  }
);

onMounted(load);
</script>
