import zlib from "node:zlib";
import type { APIRequestContext } from "@playwright/test";
import {
  decodeIngestResponse,
  encodeIngestRequest,
  type DecodedIngestResponse,
  type MessageTreeInput,
} from "./proto.js";

const PROTOBUF_MEDIA_TYPE = "application/x-protobuf";

export interface IngestCallOptions {
  protocolVersion?: string;
  gzip?: boolean;
  /**
   * - `undefined`: 自动使用环境变量 `NEOCAT_INGEST_TOKEN`（若非空）
   * - `null`: 显式不携带 `X-NC-Token`（用于测试令牌缺失）
   * - `string`: 覆盖为指定令牌
   */
  token?: string | null;
}

export interface IngestCallResult {
  httpStatus: number;
  body: DecodedIngestResponse;
  raw: Buffer;
}

function resolveToken(token: string | null | undefined): string | undefined {
  if (token === null) {
    return undefined;
  }
  if (token !== undefined) {
    return token;
  }
  const envToken = process.env.NEOCAT_INGEST_TOKEN?.trim();
  return envToken ? envToken : undefined;
}

export async function ingestTrees(
  request: APIRequestContext,
  trees: MessageTreeInput[],
  options: IngestCallOptions = {},
): Promise<IngestCallResult> {
  const encoded = encodeIngestRequest({
    protocolVersion: options.protocolVersion ?? "1.0",
    trees,
  });
  const data = options.gzip ? zlib.gzipSync(encoded) : encoded;
  return sendRawIngest(request, data, {
    contentEncoding: options.gzip ? "gzip" : undefined,
    token: options.token,
  });
}

export async function sendRawIngest(
  request: APIRequestContext,
  data: Buffer,
  options: {
    contentEncoding?: string;
    token?: string | null;
    contentType?: string;
  } = {},
): Promise<IngestCallResult> {
  const headers: Record<string, string> = {
    "Content-Type": options.contentType ?? PROTOBUF_MEDIA_TYPE,
    Accept: PROTOBUF_MEDIA_TYPE,
  };
  if (options.contentEncoding) {
    headers["Content-Encoding"] = options.contentEncoding;
  }
  const token = resolveToken(options.token);
  if (token !== undefined) {
    headers["X-NC-Token"] = token;
  }

  const response = await request.post("/api/v1/ingest", {
    headers,
    data,
  });

  const raw = await response.body();
  let body: DecodedIngestResponse;
  try {
    body = decodeIngestResponse(raw);
  } catch {
    body = {
      status: "STATUS_UNSPECIFIED",
      code: `UNDECODABLE_HTTP_${response.status()}`,
      acceptedTrees: 0,
      duplicateTrees: 0,
      droppedTrees: 0,
      rejectedTrees: 0,
      message: raw.toString("utf8").slice(0, 300),
    };
  }

  return {
    httpStatus: response.status(),
    body,
    raw,
  };
}
