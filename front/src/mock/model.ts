/**
 * Mock 数据集类型（与后端接口契约对应，技术方案 03-api-contract.md）。
 */

import type { Point } from "../api/types";

export interface PlatformProfile {
  timezone: string;
  initialized: boolean;
  slow: { url: number; sql: number; call: number; cache: number };
  channels: { email: boolean; dingtalk: boolean; feishu: boolean; telegram: boolean };
}

export interface EmailChannelConfigView {
  enabled: boolean;
  configured: boolean;
  host: string;
  port: number;
  username: string;
  hasPassword: boolean;
  from: string;
  defaultTo: string[];
  starttls: boolean;
  ssl: boolean;
}

export interface WebhookChannelConfigView {
  enabled: boolean;
  configured: boolean;
  hasWebhookUrl: boolean;
  hasSecret: boolean;
}

export interface TelegramChannelConfigView {
  enabled: boolean;
  configured: boolean;
  hasBotToken: boolean;
  chatId: string;
  apiBaseUrl: string;
}

export interface ChannelConfigsResponse {
  email: EmailChannelConfigView;
  dingtalk: WebhookChannelConfigView;
  feishu: WebhookChannelConfigView;
  telegram: TelegramChannelConfigView;
}

export interface ChannelTestResponse {
  ok: boolean;
  message: string;
}

export interface Account {
  /** 账号标识（登录名，全局唯一，形如 keith.ji）；后端不再返回数值 id。 */
  userAccount: string;
  /** 仅存在于 mock：真实后端只保存口令哈希，绝不会把口令返回给前端。 */
  password?: string;
  role: "USER" | "ADMIN" | "SUPER_ADMIN";
  status: "ENABLED" | "DISABLED";
  mustChangePassword: boolean;
}

/** 组织节点接口形态：与后端 OrgResponse 一致，成员账号走独立端点。 */
export interface OrgNode {
  id: number;
  name: string;
  parentId: number | null;
  leaf: boolean;
  memberCount: number;
}

/** 仅存在于 mock：数据集内部保存的直接成员账号；memberCount 由成员列表推导，避免两处漂移。 */
export interface MockOrgNode extends Omit<OrgNode, "memberCount"> {
  members: string[];
}

export interface ServiceRow {
  name: string;
  instances: string[];
}

export interface Sample {
  messageId: string;
  timestamp: number;
  durationMs: number;
  status: string;
  summary: string;
  traceAvailable: boolean;
}

export interface MessageNode {
  nodeId: string;
  /** 同一本地消息树内的父节点 ID；根节点为空。 */
  parentNodeId?: string | null;
  kind: string;
  category: string;
  name: string;
  status: string;
  durationMs: number;
  detail: string;
  timestamp?: number;
  downstreamService?: string | null;
}

export interface MessageTreeModel {
  messageId: string;
  traceId: string;
  rootMessageId?: string | null;
  parentMessageId?: string | null;
  callerNodeId?: string | null;
  service: string;
  instance: string;
  treeTimestamp: number;
  expired: boolean;
  nodes: MessageNode[];
}

export interface TraceNodeModel {
  nodeId: string;
  parentNodeId?: string | null;
  messageId: string;
  service: string;
  instance: string;
  kind: string;
  category: string;
  name: string;
  status: string;
  timestamp: number;
  durationMs: number;
  detail: string;
  downstreamService?: string | null;
  availability: "PRESENT" | "MISSING" | "EXPIRED";
  reason?: string | null;
  treeRoot: boolean;
  children: TraceNodeModel[];
}

export interface TraceResponseModel {
  traceId: string;
  focusMessageId?: string | null;
  expired: boolean;
  missingTrees: number;
  expiredTrees: number;
  truncated: boolean;
  roots: TraceNodeModel[];
}

export interface ThresholdLineModel {
  direction: "ABOVE" | "BELOW";
  value: number;
}

export interface Card {
  id: number;
  dashboardId: number;
  service: string;
  targetKind: string;
  targetType: string;
  targetName: string;
  metricLabels?: string | null;
  formula: string;
  unit: string;
  timeRange: string;
  thresholdLines: ThresholdLineModel[];
}

export interface AlertableTarget {
  kind: "CARD_RESULT" | "RAW_STAT";
  cardId: number;
  service: string;
  targetKind: string;
  targetType: string;
  targetName: string;
  stats: string[];
}

export interface AlertChannelOption {
  channel: string;
  available: boolean;
}

export interface Dashboard {
  id: number;
  orgId: number;
  name: string;
}

export interface AlertConditionModel {
  stat: string;
  comparator: string;
  threshold: number;
}

export interface AlertTargetModel {
  /** 目标来源：原始指标 或 卡片结果。 */
  kind: "RAW_METRIC" | "CARD_RESULT";
  cardId: number;
  service: string;
  reportKind: string;
  /** 指标对象分类，如 URL / SQL。 */
  type: string;
  /** 指标对象名称。 */
  name: string;
  /** 卡片公式引用的统计项。 */
  formulaStats?: string[];
}

export interface AlertRule {
  id: number;
  scope: "SERVICE" | "ORGANIZATION";
  orgId: number | null;
  name: string;
  description?: string;
  target: AlertTargetModel;
  combinator: "AND" | "OR";
  windowPoints: number;
  conditions: AlertConditionModel[];
  /** 收件人账号标识（登录名）列表。 */
  recipients: string[];
  channels: string[];
  enabled: boolean;
  invalid: boolean;
}

export interface DependencyRow {
  peer: string;
  calls: number;
  failureRate: number;
  avg: number;
  tp99: number;
}

export interface MetricSeriesRow {
  labels: string;
  rank: number;
  reportCount: number;
}

export interface SeriesResponse {
  service: string;
  kind: string;
  type?: string;
  name?: string;
  stat: string;
  bucketSeconds: number;
  points: Point[];
}
