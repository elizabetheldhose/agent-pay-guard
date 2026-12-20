// @vitest-environment jsdom
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { AccountLink } from "@/components/auth/account-link";

let auth: { status: string };
let demo: { demo: boolean; videoUrl: string | null } | null;

vi.mock("@/components/auth/auth-provider", () => ({ useAuth: () => auth }));
vi.mock("@/components/demo/demo-provider", () => ({ useDemo: () => demo }));

afterEach(cleanup);

describe("header account icon", () => {
  it("is a link to sign-in for a guest", () => {
    auth = { status: "guest" };
    demo = { demo: false, videoUrl: null };
    render(<AccountLink />);
    expect(screen.getByRole("link", { name: "Sign in" }).getAttribute("href")).toBe("/login");
  });

  it("is 'Try the demo' for a guest on the hosted demo", () => {
    auth = { status: "guest" };
    demo = { demo: true, videoUrl: null };
    render(<AccountLink />);
    expect(screen.getByRole("link", { name: "Try the demo" }).getAttribute("href")).toBe("/login");
  });

  it("opens the account and limits page once signed in", () => {
    auth = { status: "signedIn" };
    demo = { demo: true, videoUrl: null };
    render(<AccountLink />);
    expect(screen.getByRole("link", { name: "Account and limits" }).getAttribute("href")).toBe("/limits");
  });

  it("goes to sign-in while the session is still loading", () => {
    auth = { status: "loading" };
    demo = null;
    render(<AccountLink />);
    expect(screen.getByRole("link").getAttribute("href")).toBe("/login");
  });
});
