// The hosted demo: whether this server is the demo, and "Try the demo".

import { authRequest, type User } from "@/lib/auth";

export interface DemoConfig {
  demo: boolean;
  /** Link to the demo video; null when none is configured, and then the UI shows no link. */
  videoUrl: string | null;
}

const NOT_DEMO: DemoConfig = { demo: false, videoUrl: null };

/** Never throws: if the server cannot be asked, the normal (non-demo) experience is shown. */
export async function fetchDemoConfig(): Promise<DemoConfig> {
  try {
    const config = await authRequest<Partial<DemoConfig>>("/demo/config");
    return {
      demo: config.demo === true,
      videoUrl: typeof config.videoUrl === "string" && config.videoUrl !== "" ? config.videoUrl : null,
    };
  } catch {
    return NOT_DEMO;
  }
}

/** Creates a fresh demo user and signs them in (the session cookie is set by the response). */
export function startDemo() {
  return authRequest<User>("/demo/start", { method: "POST" });
}

/** Shown on the order the demo seeds for a new account, so it is not mistaken for a repeat charge. */
export const EARLIER_ORDER_LABEL = "Earlier order · demo history";
