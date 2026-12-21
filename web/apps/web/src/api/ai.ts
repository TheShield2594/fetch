/**
 * The optional LLM provider, and the recommendations it produces.
 */

import { request } from "./client";
import type {
  MediaType,
  OutboundFailure,
  TrendingMeta,
} from "./types";

export const aiApi = {
  getAiConfig() {
    return request<{ configured: boolean; config: Record<string, unknown> | null; lastGeneratedAt: string | null }>("/ai/config");
  },
  saveAiConfig(config: Record<string, unknown>) {
    return request<{ configured: boolean }>("/ai/config", {
      method: "POST",
      body: JSON.stringify({ config }),
    });
  },
  deleteAiConfig() {
    return request<{ configured: boolean }>("/ai/config", { method: "DELETE" });
  },
  /** The account's image-generation provider for Home folder covers (#1647), its key redacted. */
  getImageConfig() {
    return request<{ configured: boolean; config: Record<string, unknown> | null; imagesPerRequest: number; dailyLimit: number }>(
      "/ai/image-config"
    );
  },
  saveImageConfig(config: Record<string, unknown>) {
    return request<{ configured: boolean }>("/ai/image-config", { method: "POST", body: JSON.stringify({ config }) });
  },
  deleteImageConfig() {
    return request<{ configured: boolean }>("/ai/image-config", { method: "DELETE" });
  },
  testAiConfig(config: Record<string, unknown>) {
    return request<{ success: boolean; response?: string | undefined; outcome?: OutboundFailure | undefined; error?: string | undefined }>("/ai/test", {
      method: "POST",
      body: JSON.stringify({ config }),
    });
  },
  getAiRecommendations(type: MediaType, limit = 20) {
    return request<{ metas: TrendingMeta[]; reasons?: Record<string, string> | undefined }>(`/recommendations/ai?type=${type}&limit=${limit}`);
  },
};
