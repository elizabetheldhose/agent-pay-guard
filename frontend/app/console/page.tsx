"use client";

import React, {
  useState,
  useRef,
  useEffect,
  useCallback,
  DragEvent,
  ChangeEvent,
  KeyboardEvent,
} from "react";
import ReactMarkdown from "react-markdown";
import { INVESTIGATOR_MODEL_LABEL } from "@/lib/investigator";
import {
  ShieldAlert,
  UploadCloud,
  Terminal,
  Send,
  FileJson,
  FileText,
  X,
  CheckCircle2,
  AlertCircle,
  Loader2,
  Cpu,
  Fingerprint,
  ChevronRight,
} from "lucide-react";

// ---------------------------------------------------------------------------
// Types
// ---------------------------------------------------------------------------

type MessageRole = "user" | "assistant";

interface ChatMessage {
  id: string;
  role: MessageRole;
  content: string;
  /** true while this assistant message is still being streamed */
  streaming?: boolean;
}

type UploadStatus = "idle" | "requesting" | "uploading" | "done" | "error";

interface StagedFile {
  file: File;
  status: UploadStatus;
  errorMsg?: string;
  s3Key?: string;
}

// ---------------------------------------------------------------------------
// Constants
// ---------------------------------------------------------------------------

const CASE_ID_RE = /^[a-zA-Z0-9-]{1,64}$/;
const ALLOWED_TYPES = ["application/json", "text/plain"];
const MAX_FILE_BYTES = 50 * 1024 * 1024; // 50 MB

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

function uid(): string {
  return Math.random().toString(36).slice(2, 10);
}

function fileContentType(file: File): string {
  if (file.type && ALLOWED_TYPES.includes(file.type)) return file.type;
  if (file.name.endsWith(".json")) return "application/json";
  return "text/plain";
}

function fileSizeLabel(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

/** Extracts the text token from one SSE frame ("data: <JSON string>"). */
function parseSseToken(frame: string): string {
  const payload = frame.startsWith("data: ") ? frame.slice(6) : frame;
  if (!payload) return "";
  try {
    const parsed: unknown = JSON.parse(payload);
    return typeof parsed === "string" ? parsed : "";
  } catch {
    return payload; // fall back to raw text if a frame is not JSON
  }
}

// ---------------------------------------------------------------------------
// Sub-components
// ---------------------------------------------------------------------------

/** Single pulsing dot used in the streaming indicator. */
function PulseDot({ delay = "0ms" }: { delay?: string }) {
  return (
    <span
      className="inline-block w-1.5 h-1.5 rounded-full bg-cyan-400 animate-bounce"
      style={{ animationDelay: delay }}
    />
  );
}

/** Animated "AI is typing" badge shown while streaming. */
function StreamingBadge() {
  return (
    <span className="inline-flex items-center gap-1.5 px-2 py-0.5 rounded bg-zinc-800 border border-zinc-700 text-xs text-cyan-400 font-mono">
      <Cpu
        size={11}
        className="animate-spin"
        style={{ animationDuration: "2s" }}
      />
      analyzing
      <PulseDot delay="0ms" />
      <PulseDot delay="150ms" />
      <PulseDot delay="300ms" />
    </span>
  );
}

/** Avatar circle for the assistant. */
function AssistantAvatar() {
  return (
    <div className="flex-shrink-0 w-7 h-7 rounded-full bg-cyan-500/20 border border-cyan-500/40 flex items-center justify-center">
      <Fingerprint size={14} className="text-cyan-400" />
    </div>
  );
}

/** Avatar circle for the user. */
function UserAvatar() {
  return (
    <div className="flex-shrink-0 w-7 h-7 rounded-full bg-violet-500/20 border border-violet-500/40 flex items-center justify-center">
      <Terminal size={14} className="text-violet-400" />
    </div>
  );
}

/** Renders a single chat bubble. */
function ChatBubble({ message }: { message: ChatMessage }) {
  const isUser = message.role === "user";

  return (
    <div className={`flex gap-3 ${isUser ? "flex-row-reverse" : "flex-row"}`}>
      {isUser ? <UserAvatar /> : <AssistantAvatar />}

      <div
        className={`group relative max-w-[80%] rounded-xl px-4 py-3 text-sm leading-relaxed ${
          isUser
            ? "bg-violet-600/20 border border-violet-500/30 text-zinc-100 rounded-tr-none"
            : "bg-zinc-800/80 border border-zinc-700/60 text-zinc-200 rounded-tl-none"
        }`}
      >
        {isUser ? (
          <p className="whitespace-pre-wrap">{message.content}</p>
        ) : (
          <>
            <div className="prose prose-invert prose-sm max-w-none prose-p:my-1 prose-pre:bg-zinc-900 prose-pre:border prose-pre:border-zinc-700 prose-code:text-cyan-400 prose-code:bg-zinc-900 prose-code:px-1 prose-code:rounded prose-headings:text-zinc-100 prose-strong:text-zinc-100 prose-li:my-0.5">
              <ReactMarkdown>{message.content || "\u00A0"}</ReactMarkdown>
            </div>
            {message.streaming && (
              <div className="mt-2">
                <StreamingBadge />
              </div>
            )}
          </>
        )}
      </div>
    </div>
  );
}

/** File row inside the upload zone. */
function FileRow({
  staged,
  onRemove,
}: {
  staged: StagedFile;
  onRemove: () => void;
}) {
  const isJson = staged.file.name.endsWith(".json");
  const Icon = isJson ? FileJson : FileText;
  const iconColor = isJson ? "text-yellow-400" : "text-blue-400";

  const statusNode = (() => {
    switch (staged.status) {
      case "requesting":
      case "uploading":
        return <Loader2 size={14} className="animate-spin text-cyan-400" />;
      case "done":
        return <CheckCircle2 size={14} className="text-emerald-400" />;
      case "error":
        return (
          <span className="flex items-center gap-1 text-red-400 text-xs">
            <AlertCircle size={12} />
            {staged.errorMsg ?? "Failed"}
          </span>
        );
      default:
        return (
          <span className="text-zinc-500 text-xs">
            {fileSizeLabel(staged.file.size)}
          </span>
        );
    }
  })();

  return (
    <div className="flex items-center gap-2 px-3 py-2 rounded-lg bg-zinc-800/60 border border-zinc-700/50 group">
      <Icon size={16} className={`flex-shrink-0 ${iconColor}`} />
      <span className="flex-1 truncate text-xs text-zinc-300 font-mono">
        {staged.file.name}
      </span>
      <div className="flex items-center gap-2">
        {statusNode}
        {staged.status !== "uploading" && staged.status !== "requesting" && (
          <button
            onClick={onRemove}
            className="opacity-0 group-hover:opacity-100 transition-opacity text-zinc-500 hover:text-red-400"
            aria-label="Remove file"
          >
            <X size={13} />
          </button>
        )}
      </div>
    </div>
  );
}

// ---------------------------------------------------------------------------
// Main Page
// ---------------------------------------------------------------------------

export default function ForensicDashboard() {
  // --- Case ID ---
  const [caseId, setCaseId] = useState("");
  const [caseIdTouched, setCaseIdTouched] = useState(false);
  const caseIdValid = CASE_ID_RE.test(caseId);
  const caseIdError = caseIdTouched && !caseIdValid;

  // --- Upload state ---
  const [stagedFiles, setStagedFiles] = useState<StagedFile[]>([]);
  const [isDragOver, setIsDragOver] = useState(false);
  const fileInputRef = useRef<HTMLInputElement>(null);

  // --- Chat state ---
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [query, setQuery] = useState("");
  const [isStreaming, setIsStreaming] = useState(false);
  const [connectionError, setConnectionError] = useState<string | null>(null);
  const chatEndRef = useRef<HTMLDivElement>(null);
  const abortRef = useRef<AbortController | null>(null);

  // Auto-scroll chat to bottom whenever messages update
  useEffect(() => {
    chatEndRef.current?.scrollIntoView({ behavior: "smooth" });
  }, [messages]);

  // ---------------------------------------------------------------------------
  // Upload logic
  // ---------------------------------------------------------------------------

  const stageFiles = useCallback((incoming: File[]) => {
    const valid = incoming.filter((f) => {
      const ct = fileContentType(f);
      return ALLOWED_TYPES.includes(ct) && f.size <= MAX_FILE_BYTES;
    });
    const invalid = incoming.filter(
      (f) =>
        !ALLOWED_TYPES.includes(fileContentType(f)) || f.size > MAX_FILE_BYTES,
    );

    if (invalid.length > 0) {
      // Surface invalid files with an error status so the user sees why they were rejected
      const errorRows: StagedFile[] = invalid.map((f) => ({
        file: f,
        status: "error",
        errorMsg:
          f.size > MAX_FILE_BYTES
            ? `Exceeds ${fileSizeLabel(MAX_FILE_BYTES)}`
            : "Only .log / .json",
      }));
      setStagedFiles((prev) => [...prev, ...errorRows]);
    }

    const newRows: StagedFile[] = valid.map((f) => ({
      file: f,
      status: "idle",
    }));
    setStagedFiles((prev) => [...prev, ...newRows]);
  }, []);

  const handleDrop = useCallback(
    (e: DragEvent<HTMLDivElement>) => {
      e.preventDefault();
      setIsDragOver(false);
      const files = Array.from(e.dataTransfer.files);
      stageFiles(files);
    },
    [stageFiles],
  );

  const handleFileInput = useCallback(
    (e: ChangeEvent<HTMLInputElement>) => {
      const files = Array.from(e.target.files ?? []);
      stageFiles(files);
      e.target.value = "";
    },
    [stageFiles],
  );

  const uploadFile = useCallback(
    async (index: number) => {
      if (!caseIdValid) return;
      const staged = stagedFiles[index];
      if (!staged || staged.status === "done" || staged.status === "uploading")
        return;

      const updateRow = (patch: Partial<StagedFile>) =>
        setStagedFiles((prev) =>
          prev.map((r, i) => (i === index ? { ...r, ...patch } : r)),
        );

      updateRow({ status: "requesting" });

      try {
        // Step 1: Request pre-signed URL
        const presignRes = await fetch("/api/v1/uploads/presigned-url", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            caseId,
            fileName: staged.file.name,
            fileSizeBytes: staged.file.size,
            contentType: fileContentType(staged.file),
          }),
        });

        if (!presignRes.ok) {
          const msg = await presignRes.text();
          throw new Error(msg || `HTTP ${presignRes.status}`);
        }

        const { presignedUrl } = await presignRes.json();

        updateRow({ status: "uploading" });

        // Step 2: PUT directly to S3 using the pre-signed URL
        const putRes = await fetch(presignedUrl, {
          method: "PUT",
          headers: { "Content-Type": fileContentType(staged.file) },
          body: staged.file,
        });

        if (!putRes.ok) throw new Error(`S3 PUT failed: HTTP ${putRes.status}`);

        updateRow({ status: "done" });
      } catch (err) {
        updateRow({
          status: "error",
          errorMsg: err instanceof Error ? err.message : "Upload failed",
        });
      }
    },
    [caseId, caseIdValid, stagedFiles],
  );

  const removeFile = useCallback((index: number) => {
    setStagedFiles((prev) => prev.filter((_, i) => i !== index));
  }, []);

  // ---------------------------------------------------------------------------
  // Chat / SSE streaming logic
  // ---------------------------------------------------------------------------

  const handleSubmit = useCallback(async () => {
    const trimmed = query.trim();
    if (!trimmed || !caseIdValid || isStreaming) return;

    setConnectionError(null);
    setQuery("");

    // Add user message
    const userMsg: ChatMessage = { id: uid(), role: "user", content: trimmed };
    const assistantId = uid();
    const assistantMsg: ChatMessage = {
      id: assistantId,
      role: "assistant",
      content: "",
      streaming: true,
    };

    setMessages((prev) => [...prev, userMsg, assistantMsg]);
    setIsStreaming(true);

    const controller = new AbortController();
    abortRef.current = controller;

    try {
      const res = await fetch("/api/v1/forensics/chat", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ caseId, query: trimmed }),
        signal: controller.signal,
      });

      if (!res.ok) {
        const errorText = await res.text().catch(() => `HTTP ${res.status}`);
        throw new Error(errorText || `HTTP ${res.status}`);
      }

      if (!res.body) throw new Error("No response body received from server.");

      const reader = res.body.getReader();
      const decoder = new TextDecoder("utf-8");
      let buffer = "";

      while (true) {
        const { value, done } = await reader.read();
        if (done) break;

        buffer += decoder.decode(value, { stream: true });

        // SSE frames are delimited by "\n\n"; each frame is "data: <JSON string>"
        const frames = buffer.split("\n\n");
        // The last element may be an incomplete frame — keep it in the buffer
        buffer = frames.pop() ?? "";

        for (const frame of frames) {
          // The backend JSON-encodes each token so newlines survive the framing
          const token = parseSseToken(frame);
          if (!token) continue;

          setMessages((prev) =>
            prev.map((m) =>
              m.id === assistantId ? { ...m, content: m.content + token } : m,
            ),
          );
        }
      }

      // Flush any remaining buffer content (no trailing \n\n)
      if (buffer.trim()) {
        const token = parseSseToken(buffer);
        if (token) {
          setMessages((prev) =>
            prev.map((m) =>
              m.id === assistantId ? { ...m, content: m.content + token } : m,
            ),
          );
        }
      }

      // Mark streaming complete
      setMessages((prev) =>
        prev.map((m) =>
          m.id === assistantId ? { ...m, streaming: false } : m,
        ),
      );
    } catch (err) {
      if (err instanceof Error && err.name === "AbortError") {
        // User cancelled — mark as complete with whatever was received
        setMessages((prev) =>
          prev.map((m) =>
            m.id === assistantId
              ? {
                  ...m,
                  streaming: false,
                  content: m.content || "_Analysis cancelled._",
                }
              : m,
          ),
        );
      } else {
        const msg = err instanceof Error ? err.message : "Connection failed";
        setConnectionError(msg);
        // Remove the empty assistant placeholder
        setMessages((prev) => prev.filter((m) => m.id !== assistantId));
      }
    } finally {
      setIsStreaming(false);
      abortRef.current = null;
    }
  }, [caseId, caseIdValid, isStreaming, query]);

  const handleAbort = useCallback(() => {
    abortRef.current?.abort();
  }, []);

  const handleQueryKeyDown = useCallback(
    (e: KeyboardEvent<HTMLTextAreaElement>) => {
      if (e.key === "Enter" && !e.shiftKey) {
        e.preventDefault();
        handleSubmit();
      }
    },
    [handleSubmit],
  );

  const canSubmit = caseIdValid && query.trim().length > 0 && !isStreaming;

  // ---------------------------------------------------------------------------
  // Render
  // ---------------------------------------------------------------------------

  return (
    <div className="flex h-screen w-full overflow-hidden bg-zinc-950 text-zinc-100 font-sans">
      {/* ================================================================
          LEFT PANEL — Case Configuration + File Upload
          ================================================================ */}
      <aside className="flex flex-col w-[360px] min-w-[300px] max-w-[420px] border-r border-zinc-800 bg-zinc-900/60">
        {/* Header */}
        <div className="flex items-center gap-3 px-5 py-4 border-b border-zinc-800">
          <div className="flex items-center justify-center w-9 h-9 rounded-lg bg-red-500/10 border border-red-500/30">
            <ShieldAlert size={18} className="text-red-400" />
          </div>
          <div>
            <h1 className="text-sm font-semibold tracking-tight text-zinc-100">
              Fraud Forensics
            </h1>
            <p className="text-xs text-zinc-500">AI-powered case analysis</p>
          </div>
          {/* Live indicator */}
          <div className="ml-auto flex items-center gap-1.5">
            <span className="relative flex h-2 w-2">
              <span className="animate-ping absolute inline-flex h-full w-full rounded-full bg-emerald-400 opacity-75" />
              <span className="relative inline-flex rounded-full h-2 w-2 bg-emerald-500" />
            </span>
            <span className="text-xs text-zinc-500 font-mono">live</span>
          </div>
        </div>

        <div className="flex-1 overflow-y-auto px-5 py-5 space-y-6">
          {/* Case ID Input */}
          <section>
            <label className="flex items-center gap-1.5 text-xs font-medium text-zinc-400 mb-2 uppercase tracking-wider">
              <Fingerprint size={12} />
              Case Identifier
            </label>
            <div className="relative">
              <input
                type="text"
                value={caseId}
                onChange={(e) => setCaseId(e.target.value)}
                onBlur={() => setCaseIdTouched(true)}
                placeholder="e.g. CASE-2024-001"
                maxLength={64}
                className={`w-full bg-zinc-800/80 border rounded-lg px-3 py-2.5 text-sm font-mono text-zinc-100 placeholder-zinc-600 outline-none transition-colors focus:ring-1 ${
                  caseIdError
                    ? "border-red-500/60 focus:ring-red-500/40"
                    : caseIdValid
                      ? "border-emerald-500/40 focus:ring-emerald-500/30"
                      : "border-zinc-700 focus:ring-cyan-500/40"
                }`}
              />
              {caseIdValid && (
                <CheckCircle2
                  size={14}
                  className="absolute right-3 top-1/2 -translate-y-1/2 text-emerald-400"
                />
              )}
            </div>
            {caseIdError && (
              <p className="mt-1.5 text-xs text-red-400 flex items-center gap-1">
                <AlertCircle size={11} />
                Alphanumeric + hyphens only, max 64 chars
              </p>
            )}
            {!caseIdError && (
              <p className="mt-1.5 text-xs text-zinc-600">
                Scopes all evidence retrieval to this case
              </p>
            )}
          </section>

          {/* Upload Zone */}
          <section>
            <label className="flex items-center gap-1.5 text-xs font-medium text-zinc-400 mb-2 uppercase tracking-wider">
              <UploadCloud size={12} />
              Evidence Files
            </label>

            <div
              onDragOver={(e) => {
                e.preventDefault();
                setIsDragOver(true);
              }}
              onDragLeave={() => setIsDragOver(false)}
              onDrop={handleDrop}
              onClick={() => fileInputRef.current?.click()}
              className={`relative flex flex-col items-center justify-center gap-2 rounded-xl border-2 border-dashed px-4 py-8 cursor-pointer transition-colors select-none ${
                isDragOver
                  ? "border-cyan-500/60 bg-cyan-500/5"
                  : "border-zinc-700 hover:border-zinc-600 hover:bg-zinc-800/30"
              }`}
            >
              <UploadCloud
                size={28}
                className={`transition-colors ${isDragOver ? "text-cyan-400" : "text-zinc-600"}`}
              />
              <div className="text-center">
                <p className="text-xs font-medium text-zinc-400">
                  Drop <span className="text-cyan-400">.log</span> or{" "}
                  <span className="text-yellow-400">.json</span> files
                </p>
                <p className="text-xs text-zinc-600 mt-0.5">
                  or click to browse — max 50 MB
                </p>
              </div>
              {!caseIdValid && (
                <div className="absolute inset-0 rounded-xl bg-zinc-950/70 flex items-center justify-center">
                  <p className="text-xs text-zinc-500 px-4 text-center">
                    Enter a valid Case ID first
                  </p>
                </div>
              )}
            </div>

            <input
              ref={fileInputRef}
              type="file"
              multiple
              accept=".log,.json"
              className="hidden"
              onChange={handleFileInput}
            />

            {/* Staged file list */}
            {stagedFiles.length > 0 && (
              <div className="mt-3 space-y-2">
                {stagedFiles.map((sf, i) => (
                  <FileRow key={i} staged={sf} onRemove={() => removeFile(i)} />
                ))}

                {/* Upload all idle files button */}
                {caseIdValid &&
                  stagedFiles.some((f) => f.status === "idle") && (
                    <button
                      onClick={() =>
                        stagedFiles.forEach((f, i) => {
                          if (f.status === "idle") uploadFile(i);
                        })
                      }
                      className="w-full mt-1 flex items-center justify-center gap-2 rounded-lg bg-cyan-600/20 hover:bg-cyan-600/30 border border-cyan-600/40 hover:border-cyan-500/60 text-cyan-300 text-xs font-medium py-2 transition-colors"
                    >
                      <UploadCloud size={13} />
                      Upload all to S3
                    </button>
                  )}
              </div>
            )}
          </section>

          {/* Quick-start hints */}
          <section className="rounded-xl bg-zinc-800/40 border border-zinc-700/50 p-4 space-y-2">
            <p className="text-xs font-medium text-zinc-500 uppercase tracking-wider">
              Example queries
            </p>
            {[
              "Summarise the transaction anomalies for this case",
              "List all flagged entities and their risk scores",
              "What patterns indicate account takeover fraud?",
            ].map((hint) => (
              <button
                key={hint}
                onClick={() => {
                  if (caseIdValid) setQuery(hint);
                }}
                className="w-full text-left flex items-start gap-2 text-xs text-zinc-400 hover:text-cyan-300 transition-colors group"
              >
                <ChevronRight
                  size={11}
                  className="flex-shrink-0 mt-0.5 text-zinc-600 group-hover:text-cyan-500 transition-colors"
                />
                {hint}
              </button>
            ))}
          </section>
        </div>

        {/* Footer */}
        <div className="px-5 py-3 border-t border-zinc-800 flex items-center gap-2">
          <div className="w-2 h-2 rounded-full bg-cyan-500" />
          <span className="text-xs text-zinc-600 font-mono truncate">
            API proxied through this app
          </span>
        </div>
      </aside>

      {/* ================================================================
          RIGHT PANEL — Chat
          ================================================================ */}
      <main className="flex flex-col flex-1 min-w-0">
        {/* Chat header */}
        <div className="flex items-center gap-3 px-6 py-4 border-b border-zinc-800 bg-zinc-900/30">
          <div className="flex items-center justify-center w-8 h-8 rounded-lg bg-violet-500/10 border border-violet-500/30">
            <Terminal size={15} className="text-violet-400" />
          </div>
          <div>
            <h2 className="text-sm font-semibold text-zinc-100">
              Analysis Console
            </h2>
            <p className="text-xs text-zinc-500">
              {caseIdValid ? (
                <>
                  Case <span className="font-mono text-cyan-400">{caseId}</span>
                  {" — "}{INVESTIGATOR_MODEL_LABEL} · RAG
                </>
              ) : (
                "Configure a case ID to begin analysis"
              )}
            </p>
          </div>

          {isStreaming && (
            <div className="ml-auto">
              <button
                onClick={handleAbort}
                className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-red-500/10 hover:bg-red-500/20 border border-red-500/30 text-red-400 text-xs transition-colors"
              >
                <X size={12} />
                Stop
              </button>
            </div>
          )}
        </div>

        {/* Message list */}
        <div className="flex-1 overflow-y-auto px-6 py-6 space-y-5">
          {messages.length === 0 && (
            <div className="flex flex-col items-center justify-center h-full gap-4 text-center select-none">
              <div className="w-16 h-16 rounded-2xl bg-zinc-800/60 border border-zinc-700/50 flex items-center justify-center">
                <ShieldAlert size={32} className="text-zinc-600" />
              </div>
              <div className="space-y-1">
                <p className="text-zinc-400 font-medium">No analysis yet</p>
                <p className="text-sm text-zinc-600 max-w-xs">
                  Configure a case ID on the left, then ask a question below to
                  start a forensic analysis powered by Amazon Bedrock.
                </p>
              </div>
            </div>
          )}

          {messages.map((msg) => (
            <ChatBubble key={msg.id} message={msg} />
          ))}

          {/* Connection error banner */}
          {connectionError && (
            <div className="flex items-start gap-3 px-4 py-3 rounded-xl bg-red-500/10 border border-red-500/30 text-sm text-red-300">
              <AlertCircle
                size={15}
                className="flex-shrink-0 mt-0.5 text-red-400"
              />
              <div>
                <p className="font-medium text-red-400">Connection error</p>
                <p className="text-xs mt-0.5 text-red-300/80 font-mono break-all">
                  {connectionError}
                </p>
              </div>
              <button
                onClick={() => setConnectionError(null)}
                className="ml-auto flex-shrink-0 text-red-500 hover:text-red-300"
              >
                <X size={13} />
              </button>
            </div>
          )}

          <div ref={chatEndRef} />
        </div>

        {/* Input bar */}
        <div className="px-6 py-4 border-t border-zinc-800 bg-zinc-900/30">
          {!caseIdValid && (
            <p className="text-xs text-zinc-600 mb-2 flex items-center gap-1.5">
              <AlertCircle size={11} />
              Enter a valid Case ID in the left panel to unlock the chat
            </p>
          )}
          <div
            className={`flex items-end gap-3 rounded-xl border px-4 py-3 transition-colors ${
              caseIdValid
                ? "bg-zinc-800/60 border-zinc-700/60 focus-within:border-cyan-500/40"
                : "bg-zinc-900/40 border-zinc-800 opacity-50 pointer-events-none"
            }`}
          >
            <textarea
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              onKeyDown={handleQueryKeyDown}
              placeholder={
                caseIdValid
                  ? "Ask a forensic question… (Enter to send, Shift+Enter for newline)"
                  : "Configure case ID first…"
              }
              disabled={!caseIdValid || isStreaming}
              rows={1}
              className="flex-1 resize-none bg-transparent text-sm text-zinc-100 placeholder-zinc-600 outline-none leading-relaxed max-h-40 overflow-y-auto"
              style={{ fieldSizing: "content" } as React.CSSProperties}
            />

            <button
              onClick={isStreaming ? handleAbort : handleSubmit}
              disabled={!isStreaming && !canSubmit}
              className={`flex-shrink-0 flex items-center justify-center w-9 h-9 rounded-lg transition-colors ${
                isStreaming
                  ? "bg-red-500/20 hover:bg-red-500/30 border border-red-500/40 text-red-400"
                  : canSubmit
                    ? "bg-cyan-600 hover:bg-cyan-500 text-white shadow-lg shadow-cyan-900/30"
                    : "bg-zinc-700/50 text-zinc-600 cursor-not-allowed"
              }`}
              aria-label={isStreaming ? "Stop generation" : "Send message"}
            >
              {isStreaming ? (
                <Loader2 size={16} className="animate-spin" />
              ) : (
                <Send size={15} />
              )}
            </button>
          </div>
          <p className="mt-2 text-xs text-zinc-700 text-right">
            Powered by Amazon Bedrock · {INVESTIGATOR_MODEL_LABEL} · OpenSearch RAG
          </p>
        </div>
      </main>
    </div>
  );
}
