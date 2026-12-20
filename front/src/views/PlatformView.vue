<template>
  <section class="workspace-panel">
    <header class="panel-head">
      <div class="panel-title-group">
        <h2>平台配置</h2>
        <span class="panel-breadcrumb">Admin / Platform</span>
      </div>
      <span class="status">慢阈值仅影响后续分析</span>
    </header>

    <div class="platform-grid">
      <div class="platform-section">
        <div class="form-field">
          <label class="field-label">平台时区</label>
          <input class="field" :value="platform.timezone" readonly />
          <p class="field-note">
            平台时区在初始化时设定，一期运行中不允许修改；所有自然周期、环比与告警分钟点共用该时区。
          </p>
        </div>

        <div class="form-grid-2">
          <div class="form-field">
            <label class="field-label" for="slowUrl">慢 URL 阈值</label>
            <div class="input-unit-wrap">
              <input id="slowUrl" v-model.number="platform.slow.url" class="field num" type="number" />
              <span class="input-unit-suffix">ms</span>
            </div>
          </div>

          <div class="form-field">
            <label class="field-label" for="slowSql">慢 SQL 阈值</label>
            <div class="input-unit-wrap">
              <input id="slowSql" v-model.number="platform.slow.sql" class="field num" type="number" />
              <span class="input-unit-suffix">ms</span>
            </div>
          </div>

          <div class="form-field">
            <label class="field-label" for="slowCall">慢调用阈值</label>
            <div class="input-unit-wrap">
              <input id="slowCall" v-model.number="platform.slow.call" class="field num" type="number" />
              <span class="input-unit-suffix">ms</span>
            </div>
          </div>

          <div class="form-field">
            <label class="field-label" for="slowCache">慢缓存阈值</label>
            <div class="input-unit-wrap">
              <input id="slowCache" v-model.number="platform.slow.cache" class="field num" type="number" />
              <span class="input-unit-suffix">ms</span>
            </div>
          </div>
        </div>

        <div class="alert-actions">
          <button class="btn btn-primary" type="button" @click="saveSlow">保存慢阈值</button>
        </div>
      </div>

      <div class="platform-section">
        <div class="platform-section-head">
          <label class="field-label">外部通知通道（平台级配置）</label>
          <span class="field-note">密钥类字段不会明文回显，留空将沿用已保存值</span>
        </div>

        <div v-if="!canManageChannels" class="channel-row">
          <label class="channel-item"><input :checked="platform.channels.feishu" type="checkbox" disabled /> 飞书</label>
          <label class="channel-item"><input :checked="platform.channels.dingtalk" type="checkbox" disabled /> 钉钉</label>
          <label class="channel-item"><input :checked="platform.channels.telegram" type="checkbox" disabled /> Telegram</label>
          <label class="channel-item"><input :checked="platform.channels.email" type="checkbox" disabled /> 邮件</label>
        </div>

        <div v-else class="channel-cards">
          <!-- 飞书 -->
          <article class="channel-card">
            <header class="channel-card-head">
              <label class="channel-item">
                <input v-model="platform.channels.feishu" type="checkbox" />
                <strong>飞书（群机器人）</strong>
              </label>
              <div class="channel-card-tools">
                <span class="status" :class="configs.feishu.configured ? 'success' : ''">
                  {{ configs.feishu.configured ? "已配置" : "未配置" }}
                </span>
                <button
                  class="btn btn-sm"
                  type="button"
                  :disabled="testingChannel === 'FEISHU'"
                  @click="testChannel('FEISHU')"
                >
                  {{ testingChannel === "FEISHU" ? "发送中…" : "测试发送" }}
                </button>
              </div>
            </header>
            <div class="form-grid-2">
              <div class="form-field">
                <label class="field-label" for="feishuWebhook">Webhook URL</label>
                <input
                  id="feishuWebhook"
                  v-model="form.feishu.webhookUrl"
                  class="field"
                  type="password"
                  autocomplete="off"
                  :placeholder="configs.feishu.hasWebhookUrl ? '已配置，留空保持不变' : 'https://open.feishu.cn/open-apis/bot/v2/hook/...'"
                />
              </div>
              <div class="form-field">
                <label class="field-label" for="feishuSecret">签名密钥（可选）</label>
                <input
                  id="feishuSecret"
                  v-model="form.feishu.secret"
                  class="field"
                  type="password"
                  autocomplete="off"
                  :placeholder="configs.feishu.hasSecret ? '已配置，留空保持不变' : '开启签名校验时填写'"
                />
              </div>
            </div>
          </article>

          <!-- 钉钉 -->
          <article class="channel-card">
            <header class="channel-card-head">
              <label class="channel-item">
                <input v-model="platform.channels.dingtalk" type="checkbox" />
                <strong>钉钉（群机器人）</strong>
              </label>
              <div class="channel-card-tools">
                <span class="status" :class="configs.dingtalk.configured ? 'success' : ''">
                  {{ configs.dingtalk.configured ? "已配置" : "未配置" }}
                </span>
                <button
                  class="btn btn-sm"
                  type="button"
                  :disabled="testingChannel === 'DINGTALK'"
                  @click="testChannel('DINGTALK')"
                >
                  {{ testingChannel === "DINGTALK" ? "发送中…" : "测试发送" }}
                </button>
              </div>
            </header>
            <div class="form-grid-2">
              <div class="form-field">
                <label class="field-label" for="dingtalkWebhook">Webhook URL</label>
                <input
                  id="dingtalkWebhook"
                  v-model="form.dingtalk.webhookUrl"
                  class="field"
                  type="password"
                  autocomplete="off"
                  :placeholder="configs.dingtalk.hasWebhookUrl ? '已配置，留空保持不变' : 'https://oapi.dingtalk.com/robot/send?access_token=...'"
                />
              </div>
              <div class="form-field">
                <label class="field-label" for="dingtalkSecret">加签密钥（可选）</label>
                <input
                  id="dingtalkSecret"
                  v-model="form.dingtalk.secret"
                  class="field"
                  type="password"
                  autocomplete="off"
                  :placeholder="configs.dingtalk.hasSecret ? '已配置，留空保持不变' : 'SEC...（开启加签时填写）'"
                />
              </div>
            </div>
          </article>

          <!-- Telegram -->
          <article class="channel-card">
            <header class="channel-card-head">
              <label class="channel-item">
                <input v-model="platform.channels.telegram" type="checkbox" />
                <strong>Telegram（Bot）</strong>
              </label>
              <div class="channel-card-tools">
                <span class="status" :class="configs.telegram.configured ? 'success' : ''">
                  {{ configs.telegram.configured ? "已配置" : "未配置" }}
                </span>
                <button
                  class="btn btn-sm"
                  type="button"
                  :disabled="testingChannel === 'TELEGRAM'"
                  @click="testChannel('TELEGRAM')"
                >
                  {{ testingChannel === "TELEGRAM" ? "发送中…" : "测试发送" }}
                </button>
              </div>
            </header>
            <div class="form-grid-2">
              <div class="form-field">
                <label class="field-label" for="tgToken">Bot Token</label>
                <input
                  id="tgToken"
                  v-model="form.telegram.botToken"
                  class="field"
                  type="password"
                  autocomplete="off"
                  :placeholder="configs.telegram.hasBotToken ? '已配置，留空保持不变' : '123456789:AA...'"
                />
              </div>
              <div class="form-field">
                <label class="field-label" for="tgChatId">Chat ID</label>
                <input
                  id="tgChatId"
                  v-model="form.telegram.chatId"
                  class="field"
                  type="text"
                  placeholder="群组或频道 ID，如 -1001234567890"
                />
              </div>
              <div class="form-field channel-span-2">
                <label class="field-label" for="tgApiBaseUrl">API 基础地址（可选）</label>
                <input
                  id="tgApiBaseUrl"
                  v-model="form.telegram.apiBaseUrl"
                  class="field"
                  type="text"
                  placeholder="留空默认 https://api.telegram.org"
                />
              </div>
            </div>
          </article>

          <!-- 邮件 -->
          <article class="channel-card">
            <header class="channel-card-head">
              <label class="channel-item">
                <input v-model="platform.channels.email" type="checkbox" />
                <strong>邮件（SMTP）</strong>
              </label>
              <div class="channel-card-tools">
                <span class="status" :class="configs.email.configured ? 'success' : ''">
                  {{ configs.email.configured ? "已配置" : "未配置" }}
                </span>
                <button
                  class="btn btn-sm"
                  type="button"
                  :disabled="testingChannel === 'EMAIL'"
                  @click="testChannel('EMAIL')"
                >
                  {{ testingChannel === "EMAIL" ? "发送中…" : "测试发送" }}
                </button>
              </div>
            </header>
            <div class="form-grid-2">
              <div class="form-field">
                <label class="field-label" for="smtpHost">SMTP 主机</label>
                <input id="smtpHost" v-model="form.email.host" class="field" type="text" placeholder="smtp.exmail.qq.com" />
              </div>
              <div class="form-field">
                <label class="field-label" for="smtpPort">SMTP 端口</label>
                <input id="smtpPort" v-model.number="form.email.port" class="field num" type="number" min="1" max="65535" />
              </div>
              <div class="form-field">
                <label class="field-label" for="smtpUser">SMTP 用户名</label>
                <input id="smtpUser" v-model="form.email.username" class="field" type="text" placeholder="alerts@example.com" />
              </div>
              <div class="form-field">
                <label class="field-label" for="smtpPass">SMTP 密码 / 授权码</label>
                <input
                  id="smtpPass"
                  v-model="form.email.password"
                  class="field"
                  type="password"
                  autocomplete="off"
                  :placeholder="configs.email.hasPassword ? '已配置，留空保持不变' : '填写 SMTP 密码或授权码'"
                />
              </div>
              <div class="form-field">
                <label class="field-label" for="smtpFrom">发件人邮箱</label>
                <input id="smtpFrom" v-model="form.email.from" class="field" type="email" placeholder="neocat@example.com" />
              </div>
              <div class="form-field">
                <label class="field-label" for="smtpDefaultTo">默认收件邮箱（逗号分隔）</label>
                <input
                  id="smtpDefaultTo"
                  v-model="form.email.defaultToText"
                  class="field"
                  type="text"
                  placeholder="ops@example.com, oncall@example.com"
                />
              </div>
            </div>
            <div class="channel-row">
              <label class="channel-item"><input v-model="form.email.ssl" type="checkbox" /> 启用 SSL</label>
              <label class="channel-item"><input v-model="form.email.starttls" type="checkbox" /> 启用 STARTTLS</label>
            </div>
          </article>
        </div>

        <div v-if="canManageChannels" class="alert-actions">
          <button class="btn btn-primary" type="button" @click="saveChannels">保存通道配置</button>
        </div>
      </div>

      <p v-if="message" class="form-success" role="status">{{ message }}</p>
      <p v-if="error" class="form-error" role="alert">{{ error }}</p>
    </div>

    <p class="hint">未配置好或未启用的外部通道不可在告警规则中选择；发送测试消息前请先保存配置。</p>
  </section>
</template>

<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, ApiError } from "../api";
import type { ChannelConfigsResponse, ChannelTestResponse, PlatformProfile } from "../mock/model";

const platform = ref<PlatformProfile>({
  timezone: "",
  initialized: true,
  slow: { url: 0, sql: 0, call: 0, cache: 0 },
  channels: { email: false, dingtalk: false, feishu: false, telegram: false },
});

const configs = ref<ChannelConfigsResponse>({
  email: {
    enabled: false,
    configured: false,
    host: "",
    port: 465,
    username: "",
    hasPassword: false,
    from: "",
    defaultTo: [],
    starttls: false,
    ssl: true,
  },
  dingtalk: { enabled: false, configured: false, hasWebhookUrl: false, hasSecret: false },
  feishu: { enabled: false, configured: false, hasWebhookUrl: false, hasSecret: false },
  telegram: { enabled: false, configured: false, hasBotToken: false, chatId: "", apiBaseUrl: "" },
});

const form = ref({
  email: {
    host: "",
    port: 465,
    username: "",
    password: "",
    from: "",
    defaultToText: "",
    starttls: false,
    ssl: true,
  },
  dingtalk: {
    webhookUrl: "",
    secret: "",
  },
  feishu: {
    webhookUrl: "",
    secret: "",
  },
  telegram: {
    botToken: "",
    chatId: "",
    apiBaseUrl: "",
  },
});

const canManageChannels = ref(false);
const testingChannel = ref<string | null>(null);
const message = ref("");
const error = ref("");

function syncFormFromConfigs(data: ChannelConfigsResponse) {
  configs.value = data;
  form.value.email = {
    host: data.email.host ?? "",
    port: data.email.port || 465,
    username: data.email.username ?? "",
    password: "",
    from: data.email.from ?? "",
    defaultToText: (data.email.defaultTo ?? []).join(", "),
    starttls: Boolean(data.email.starttls),
    ssl: Boolean(data.email.ssl),
  };
  form.value.dingtalk = { webhookUrl: "", secret: "" };
  form.value.feishu = { webhookUrl: "", secret: "" };
  form.value.telegram = {
    botToken: "",
    chatId: data.telegram.chatId ?? "",
    apiBaseUrl: data.telegram.apiBaseUrl ?? "",
  };
}

async function loadChannelConfigs() {
  try {
    const data = await api<ChannelConfigsResponse>("/platform/channels/configs");
    canManageChannels.value = true;
    syncFormFromConfigs(data);
  } catch (e) {
    if (e instanceof ApiError && e.status === 403) {
      canManageChannels.value = false;
      return;
    }
    throw e;
  }
}

async function load() {
  platform.value = await api<PlatformProfile>("/platform");
  await loadChannelConfigs();
}

async function saveSlow() {
  error.value = "";
  message.value = "";
  try {
    platform.value = await api<PlatformProfile>("/platform/slow-thresholds", {
      method: "PUT",
      body: { ...platform.value.slow },
    });
    message.value = "慢阈值已保存，只影响后续分析。";
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "保存失败";
  }
}

function parseEmailList(raw: string): string[] {
  return raw
    .split(/[\n,;，；]+/)
    .map((item) => item.trim())
    .filter(Boolean);
}

async function saveChannels() {
  error.value = "";
  message.value = "";
  try {
    platform.value = await api<PlatformProfile>("/platform/channels", {
      method: "PUT",
      body: {
        email: platform.value.channels.email,
        dingtalk: platform.value.channels.dingtalk,
        feishu: platform.value.channels.feishu,
        telegram: platform.value.channels.telegram,
        emailConfig: {
          host: form.value.email.host,
          port: form.value.email.port,
          username: form.value.email.username,
          password: form.value.email.password || null,
          from: form.value.email.from,
          defaultTo: parseEmailList(form.value.email.defaultToText),
          starttls: form.value.email.starttls,
          ssl: form.value.email.ssl,
        },
        dingtalkConfig: {
          webhookUrl: form.value.dingtalk.webhookUrl || null,
          secret: form.value.dingtalk.secret || null,
        },
        feishuConfig: {
          webhookUrl: form.value.feishu.webhookUrl || null,
          secret: form.value.feishu.secret || null,
        },
        telegramConfig: {
          botToken: form.value.telegram.botToken || null,
          chatId: form.value.telegram.chatId,
          apiBaseUrl: form.value.telegram.apiBaseUrl || null,
        },
      },
    });
    await loadChannelConfigs();
    message.value = "通知通道配置已保存。";
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "保存失败";
  }
}

async function testChannel(channel: string) {
  error.value = "";
  message.value = "";
  testingChannel.value = channel;
  try {
    const res = await api<ChannelTestResponse>(`/platform/channels/${channel}/test`, {
      method: "POST",
    });
    if (res.ok) {
      message.value = `${channel} 测试成功：${res.message}`;
    } else {
      error.value = `${channel} 测试失败：${res.message}`;
    }
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "测试发送失败";
  } finally {
    testingChannel.value = null;
  }
}

onMounted(load);
</script>
