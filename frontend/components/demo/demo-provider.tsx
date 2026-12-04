"use client";

import { createContext, useContext, useEffect, useState } from "react";
import { fetchDemoConfig, type DemoConfig } from "@/lib/demo";

/** null until the server has answered. */
const DemoContext = createContext<DemoConfig | null>(null);

export function DemoProvider({ children }: { children: React.ReactNode }) {
  const [config, setConfig] = useState<DemoConfig | null>(null);

  useEffect(() => {
    let cancelled = false;
    fetchDemoConfig().then((value) => {
      if (!cancelled) setConfig(value);
    });
    return () => {
      cancelled = true;
    };
  }, []);

  return <DemoContext.Provider value={config}>{children}</DemoContext.Provider>;
}

/** The demo settings, or null while they are still loading. */
export function useDemo(): DemoConfig | null {
  return useContext(DemoContext);
}
