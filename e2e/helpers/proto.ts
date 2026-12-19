import crypto from "node:crypto";
import path from "node:path";
import protobuf from "protobufjs";

const PROTO_PATH = path.resolve(__dirname, "../../proto/neocat/ingest/v1/ingest.proto");

const root = protobuf.loadSync(PROTO_PATH);
const IngestRequestType = root.lookupType("neocat.ingest.v1.IngestRequest");
const IngestResponseType = root.lookupType("neocat.ingest.v1.IngestResponse");

export type NodeKindName =
  | "KIND_UNSPECIFIED"
  | "TRANSACTION"
  | "EVENT"
  | "HEARTBEAT"
  | "METRIC";

export type IngestStatusName =
  | "STATUS_UNSPECIFIED"
  | "ACCEPTED"
  | "DUPLICATE"
  | "DROPPED"
  | "REJECTED";

export interface MetricValueInput {
  name: string;
  value?: number;
  labels?: Record<string, string>;
}

export interface HeartbeatInput {
  heapUsedBytes?: number;
  heapMaxBytes?: number;
  gcCount?: number;
  gcTimeMs?: number;
  threadCount?: number;
  youngUsedBytes?: number;
  youngCommittedBytes?: number;
  youngMaxBytes?: number;
  oldUsedBytes?: number;
  oldCommittedBytes?: number;
  oldMaxBytes?: number;
  metaspaceUsedBytes?: number;
  metaspaceCommittedBytes?: number;
  metaspaceMaxBytes?: number;
  youngGcCount?: number;
  youngGcTimeMs?: number;
  oldGcCount?: number;
  oldGcTimeMs?: number;
  fullGcCount?: number;
  fullGcTimeMs?: number;
  presenceAware?: boolean;
}

export interface RemoteCallInput {
  downstreamService: string;
  downstreamAddress?: string;
  callType?: string;
  status?: string;
}

export interface ExceptionInfoInput {
  exceptionName: string;
  exceptionMessage?: string;
  stackTrace?: string;
}

export interface NodeInput {
  nodeId?: string;
  kind: NodeKindName;
  category: string;
  name: string;
  status?: string;
  timestamp: number;
  durationMs?: number;
  parentNodeId?: string;
  metric?: MetricValueInput;
  heartbeat?: HeartbeatInput;
  remoteCall?: RemoteCallInput;
  exception?: ExceptionInfoInput;
  tags?: Record<string, string>;
}

export interface MessageTreeInput {
  serviceName: string;
  instanceId: string;
  messageId?: string;
  rootMessageId?: string;
  parentMessageId?: string;
  treeTimestamp?: number;
  nodes: NodeInput[];
  traceId?: string;
  callerNodeId?: string;
}

export interface IngestRequestInput {
  protocolVersion?: string;
  trees: MessageTreeInput[];
}

export interface DecodedIngestResponse {
  status: IngestStatusName;
  code: string;
  acceptedTrees: number;
  duplicateTrees: number;
  droppedTrees: number;
  rejectedTrees: number;
  message: string;
}

export function randomTraceId(): string {
  return crypto.randomBytes(16).toString("hex");
}

export function randomNodeId(): string {
  return crypto.randomBytes(8).toString("hex");
}

export function messageIdOf(traceId: string, rootNodeId: string): string {
  return `${traceId}-${rootNodeId}`;
}

export function uniqueService(suite: string): string {
  const ts = Date.now().toString(36);
  const rand = crypto.randomBytes(2).toString("hex");
  return `e2e-${suite}-${ts}-${rand}`;
}

function stripUndefined<T extends Record<string, unknown>>(obj: T): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(obj)) {
    if (v !== undefined) {
      out[k] = v;
    }
  }
  return out;
}

function normalizeNode(node: NodeInput): Record<string, unknown> {
  const normalized: Record<string, unknown> = {
    nodeId: node.nodeId ?? randomNodeId(),
    kind: node.kind,
    category: node.category,
    name: node.name,
    status: node.status ?? "0",
    timestamp: node.timestamp,
    durationMs: node.durationMs ?? 0,
  };
  if (node.parentNodeId !== undefined) {
    normalized.parentNodeId = node.parentNodeId;
  }
  if (node.metric !== undefined) {
    normalized.metric = {
      name: node.metric.name,
      value: node.metric.value ?? 1,
      labels: node.metric.labels ?? {},
    };
  }
  if (node.heartbeat !== undefined) {
    const hb = stripUndefined({
      ...node.heartbeat,
      presenceAware: node.heartbeat.presenceAware ?? true,
    });
    normalized.heartbeat = hb;
  }
  if (node.remoteCall !== undefined) {
    normalized.remoteCall = {
      downstreamService: node.remoteCall.downstreamService,
      downstreamAddress: node.remoteCall.downstreamAddress ?? "",
      callType: node.remoteCall.callType ?? "HTTP",
      status: node.remoteCall.status ?? "0",
    };
  }
  if (node.exception !== undefined) {
    normalized.exception = {
      exceptionName: node.exception.exceptionName,
      exceptionMessage: node.exception.exceptionMessage ?? "",
      stackTrace: node.exception.stackTrace ?? "",
    };
  }
  if (node.tags !== undefined) {
    normalized.tags = node.tags;
  }
  return normalized;
}

export interface BuiltTree extends MessageTreeInput {
  traceId: string;
  messageId: string;
  treeTimestamp: number;
  nodes: Array<NodeInput & { nodeId: string }>;
}

export function buildTree(input: MessageTreeInput): BuiltTree {
  const traceId = input.traceId ?? randomTraceId();
  const nodes = input.nodes.map((n) => ({
    ...n,
    nodeId: n.nodeId ?? randomNodeId(),
    status: n.status ?? "0",
  }));
  const rootNode = nodes.find((n) => !n.parentNodeId) ?? nodes[0];
  const messageId = input.messageId ?? messageIdOf(traceId, rootNode?.nodeId ?? randomNodeId());
  const earliestTs =
    input.treeTimestamp ??
    (nodes.length > 0 ? Math.min(...nodes.map((n) => n.timestamp)) : Date.now());

  return {
    ...input,
    traceId,
    messageId,
    treeTimestamp: earliestTs,
    nodes,
  };
}

export function txNode(params: {
  nodeId?: string;
  category: string;
  name: string;
  timestamp: number;
  durationMs: number;
  status?: string;
  parentNodeId?: string;
  remoteCall?: RemoteCallInput;
  exception?: ExceptionInfoInput;
  tags?: Record<string, string>;
}): NodeInput & { nodeId: string } {
  return {
    nodeId: params.nodeId ?? randomNodeId(),
    kind: "TRANSACTION",
    category: params.category,
    name: params.name,
    status: params.status ?? "0",
    timestamp: params.timestamp,
    durationMs: params.durationMs,
    parentNodeId: params.parentNodeId,
    remoteCall: params.remoteCall,
    exception: params.exception,
    tags: params.tags,
  };
}

export function eventNode(params: {
  nodeId?: string;
  category: string;
  name: string;
  timestamp: number;
  status?: string;
  parentNodeId?: string;
  exception?: ExceptionInfoInput;
  tags?: Record<string, string>;
}): NodeInput & { nodeId: string } {
  return {
    nodeId: params.nodeId ?? randomNodeId(),
    kind: "EVENT",
    category: params.category,
    name: params.name,
    status: params.status ?? "0",
    timestamp: params.timestamp,
    durationMs: 0,
    parentNodeId: params.parentNodeId,
    exception: params.exception,
    tags: params.tags,
  };
}

export function metricNode(params: {
  nodeId?: string;
  metricName: string;
  value?: number;
  labels?: Record<string, string>;
  timestamp: number;
  parentNodeId?: string;
}): NodeInput & { nodeId: string } {
  return {
    nodeId: params.nodeId ?? randomNodeId(),
    kind: "METRIC",
    category: params.metricName,
    name: params.metricName,
    status: "0",
    timestamp: params.timestamp,
    durationMs: 0,
    parentNodeId: params.parentNodeId,
    metric: {
      name: params.metricName,
      value: params.value ?? 1,
      labels: params.labels ?? {},
    },
  };
}

export function heartbeatNode(params: {
  nodeId?: string;
  timestamp: number;
  heartbeat: HeartbeatInput;
  parentNodeId?: string;
}): NodeInput & { nodeId: string } {
  return {
    nodeId: params.nodeId ?? randomNodeId(),
    kind: "HEARTBEAT",
    category: "jvm",
    name: "jvm.heartbeat",
    status: "0",
    timestamp: params.timestamp,
    durationMs: 0,
    parentNodeId: params.parentNodeId,
    heartbeat: {
      presenceAware: true,
      ...params.heartbeat,
    },
  };
}

export function encodeIngestRequest(req: IngestRequestInput): Buffer {
  const payload = {
    protocolVersion: req.protocolVersion ?? "1.0",
    trees: req.trees.map((tree) => {
      const normalizedNodes = tree.nodes.map(normalizeNode);
      const earliestTs =
        tree.treeTimestamp ??
        (tree.nodes.length > 0 ? Math.min(...tree.nodes.map((n) => n.timestamp)) : Date.now());
      return stripUndefined({
        serviceName: tree.serviceName,
        instanceId: tree.instanceId,
        messageId: tree.messageId ?? "",
        rootMessageId: tree.rootMessageId,
        parentMessageId: tree.parentMessageId,
        treeTimestamp: earliestTs,
        nodes: normalizedNodes,
        traceId: tree.traceId,
        callerNodeId: tree.callerNodeId,
      });
    }),
  };

  const message = IngestRequestType.fromObject(payload);
  return Buffer.from(IngestRequestType.encode(message).finish());
}

export function decodeIngestResponse(buf: Buffer | Uint8Array): DecodedIngestResponse {
  const decoded = IngestResponseType.decode(buf);
  const obj = IngestResponseType.toObject(decoded, {
    enums: String,
    longs: Number,
    defaults: true,
  }) as Partial<DecodedIngestResponse>;

  return {
    status: (obj.status as IngestStatusName) ?? "STATUS_UNSPECIFIED",
    code: obj.code ?? "",
    acceptedTrees: obj.acceptedTrees ?? 0,
    duplicateTrees: obj.duplicateTrees ?? 0,
    droppedTrees: obj.droppedTrees ?? 0,
    rejectedTrees: obj.rejectedTrees ?? 0,
    message: obj.message ?? "",
  };
}
