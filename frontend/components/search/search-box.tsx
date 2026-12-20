"use client";

import { useRouter } from "next/navigation";
import {
  useEffect,
  useId,
  useRef,
  useState,
  useSyncExternalStore,
  type FormEvent,
  type KeyboardEvent,
} from "react";
import { Search } from "lucide-react";
import { formatPaise, type ProductListDto } from "@/lib/api";
import {
  DEBOUNCE_MS,
  MAX_QUERY_LENGTH,
  MIN_QUERY_LENGTH,
  fetchSuggestions,
  isApplePlatform,
  productPageUrl,
  searchPageUrl,
  shortcutHint,
} from "@/lib/search";
import { pluralize } from "@/lib/plural";

type Status = "idle" | "loading" | "ready" | "error";

const noopSubscribe = () => () => {};

function isEditableElement(element: EventTarget | null): boolean {
  if (!(element instanceof HTMLElement)) return false;
  if (element.isContentEditable) return true;
  return ["INPUT", "TEXTAREA", "SELECT"].includes(element.tagName);
}

/**
 * The home and results page search box: a combobox with live suggestions.
 * The server renders it as a plain GET form to /search, so Enter works even before the script loads.
 */
export function SearchBox({
  initialQuery = "",
  className = "mt-5",
}: {
  initialQuery?: string;
  className?: string;
}) {
  const router = useRouter();
  const listboxId = useId();
  const optionId = (index: number) => `${listboxId}-option-${index}`;
  const containerRef = useRef<HTMLFormElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);

  const [value, setValue] = useState(initialQuery);
  // The text that triggers a fetch. It stays empty until the shopper types, so a pre-filled box on the
  // results page does not fetch suggestions nobody asked for.
  const [term, setTerm] = useState("");
  const [items, setItems] = useState<ProductListDto[]>([]);
  const [status, setStatus] = useState<Status>("idle");
  const [open, setOpen] = useState(false);
  const [activeIndex, setActiveIndex] = useState(-1);

  // Empty on the server and the first paint, then the real hint: no hydration mismatch.
  const hint = useSyncExternalStore(noopSubscribe, shortcutHint, () => "");

  const trimmed = value.trim();
  const tooShort = trimmed.length < MIN_QUERY_LENGTH;
  const hasItems = !tooShort && status === "ready" && items.length > 0;
  // The listbox holds the suggestions plus a final "See all results" option.
  const optionCount = hasItems ? items.length + 1 : 0;
  const expanded = open && hasItems;

  // Debounced fetch. Cleaning up on every keystroke clears the pending timer and aborts the request
  // in flight; the aborted check keeps a late answer from overwriting a newer one.
  useEffect(() => {
    const query = term.trim();
    if (query.length < MIN_QUERY_LENGTH) return;
    const controller = new AbortController();
    const timer = setTimeout(() => {
      setStatus("loading");
      fetchSuggestions(query, controller.signal)
        .then((results) => {
          if (controller.signal.aborted) return;
          setItems(results);
          setStatus("ready");
        })
        .catch(() => {
          if (controller.signal.aborted) return;
          setItems([]);
          setStatus("error");
        });
    }, DEBOUNCE_MS);
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [term]);

  // Ctrl+K (Command+K on Mac) focuses the box from anywhere, unless the shopper is typing elsewhere.
  useEffect(() => {
    function onKeyDown(event: globalThis.KeyboardEvent) {
      if (event.key.toLowerCase() !== "k" || event.altKey || event.shiftKey) {
        return;
      }
      const modifier = isApplePlatform() ? event.metaKey : event.ctrlKey;
      if (!modifier) return;
      if (event.target !== inputRef.current && isEditableElement(event.target)) {
        return;
      }
      event.preventDefault();
      inputRef.current?.focus();
      inputRef.current?.select();
    }
    document.addEventListener("keydown", onKeyDown);
    return () => document.removeEventListener("keydown", onKeyDown);
  }, []);

  // A press outside the box closes the dropdown.
  useEffect(() => {
    function onPointerDown(event: PointerEvent) {
      if (
        event.target instanceof Node &&
        !containerRef.current?.contains(event.target)
      ) {
        setOpen(false);
        setActiveIndex(-1);
      }
    }
    document.addEventListener("pointerdown", onPointerDown);
    return () => document.removeEventListener("pointerdown", onPointerDown);
  }, []);

  function close() {
    setOpen(false);
    setActiveIndex(-1);
  }

  function goToResults() {
    if (trimmed.length === 0) return;
    close();
    router.push(searchPageUrl(trimmed));
  }

  function choose(index: number) {
    if (index >= 0 && index < items.length) {
      close();
      router.push(productPageUrl(items[index].slug));
    } else {
      goToResults();
    }
  }

  function onChange(next: string) {
    setValue(next);
    setTerm(next);
    setActiveIndex(-1);
    setOpen(true);
  }

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    if (expanded && activeIndex >= 0) {
      choose(activeIndex);
    } else {
      goToResults();
    }
  }

  function onKeyDown(event: KeyboardEvent<HTMLInputElement>) {
    switch (event.key) {
      case "ArrowDown":
      case "ArrowUp": {
        if (optionCount === 0) return;
        event.preventDefault();
        if (!open) {
          setOpen(true);
          return;
        }
        const step = event.key === "ArrowDown" ? 1 : -1;
        setActiveIndex((current) =>
          current === -1
            ? step === 1
              ? 0
              : optionCount - 1
            : (current + step + optionCount) % optionCount,
        );
        break;
      }
      case "Escape":
        // First press closes the list; a second press clears the box.
        event.preventDefault();
        if (expanded || open) {
          close();
        } else {
          setValue("");
          setTerm("");
        }
        break;
    }
  }

  let announcement = "";
  if (open && !tooShort) {
    if (status === "loading") announcement = "Searching";
    else if (status === "error") announcement = "Couldn’t load suggestions";
    else if (status === "ready") {
      announcement =
        items.length === 0
          ? "No matches"
          : pluralize(items.length, "suggestion");
    }
  }

  return (
    <form
      ref={containerRef}
      role="search"
      action="/search"
      onSubmit={onSubmit}
      className={`relative ${className}`}
    >
      <label className="flex min-h-12 items-center gap-3 rounded-2xl border border-line bg-white px-4 shadow-sm focus-within:ring-2 focus-within:ring-ink">
        <Search size={19} className="shrink-0 text-muted" aria-hidden="true" />
        <span className="sr-only">Search groceries</span>
        <input
          ref={inputRef}
          name="q"
          type="search"
          role="combobox"
          aria-expanded={expanded}
          aria-controls={listboxId}
          aria-autocomplete="list"
          aria-activedescendant={
            expanded && activeIndex >= 0 ? optionId(activeIndex) : undefined
          }
          autoComplete="off"
          enterKeyHint="search"
          maxLength={MAX_QUERY_LENGTH}
          placeholder="Search fruits, milk, snacks..."
          value={value}
          onChange={(event) => onChange(event.target.value)}
          onFocus={() => setOpen(true)}
          onKeyDown={onKeyDown}
          className="min-w-0 flex-1 bg-transparent text-sm text-ink outline-none placeholder:text-muted"
        />
        {hint ? (
          <kbd
            aria-hidden="true"
            className="hidden rounded-md bg-ground px-2 py-1 text-[10px] text-muted sm:inline"
          >
            {hint}
          </kbd>
        ) : null}
      </label>

      <div role="status" className="sr-only">
        {announcement}
      </div>

      {open && !tooShort && status === "loading" && !hasItems ? (
        <Panel>
          <p className="px-4 py-3 text-sm text-muted">Searching…</p>
        </Panel>
      ) : null}
      {open && !tooShort && status === "error" ? (
        <Panel>
          <p className="px-4 py-3 text-sm text-muted">
            Couldn’t load suggestions. Press Enter to search.
          </p>
        </Panel>
      ) : null}
      {open && !tooShort && status === "ready" && items.length === 0 ? (
        <Panel>
          <p className="px-4 py-3 text-sm text-muted">
            No matches for “{trimmed}”.
          </p>
        </Panel>
      ) : null}

      <Panel hidden={!expanded}>
        <ul
          id={listboxId}
          role="listbox"
          aria-label="Product suggestions"
          className="py-1"
        >
          {hasItems
            ? items.map((product, index) => (
                <li
                  key={product.id}
                  id={optionId(index)}
                  role="option"
                  aria-selected={activeIndex === index}
                  // Keep focus in the input while the pointer picks a row.
                  onMouseDown={(event) => event.preventDefault()}
                  onClick={() => choose(index)}
                  onMouseEnter={() => setActiveIndex(index)}
                  className={`flex cursor-pointer items-center justify-between gap-3 px-4 py-2.5 ${
                    activeIndex === index ? "bg-lime-tint" : ""
                  }`}
                >
                  <span className="min-w-0">
                    <span className="block truncate text-sm font-semibold text-ink">
                      {product.name}
                    </span>
                    <span className="block truncate text-xs text-muted">
                      {product.categoryName} · {product.unitLabel}
                    </span>
                  </span>
                  <span className="shrink-0 text-xs font-semibold text-ink">
                    {product.stockQty === 0
                      ? "Out of stock"
                      : formatPaise(product.pricePaise)}
                  </span>
                </li>
              ))
            : null}
          {hasItems ? (
            <li
              id={optionId(items.length)}
              role="option"
              aria-selected={activeIndex === items.length}
              onMouseDown={(event) => event.preventDefault()}
              onClick={() => choose(items.length)}
              onMouseEnter={() => setActiveIndex(items.length)}
              className={`cursor-pointer border-t border-line px-4 py-2.5 text-sm font-semibold text-success ${
                activeIndex === items.length ? "bg-lime-tint" : ""
              }`}
            >
              See all results for “{trimmed}”
            </li>
          ) : null}
        </ul>
      </Panel>
    </form>
  );
}

function Panel({
  children,
  hidden = false,
}: {
  children: React.ReactNode;
  hidden?: boolean;
}) {
  return (
    <div
      hidden={hidden}
      className="absolute left-0 right-0 top-full z-30 mt-2 overflow-hidden rounded-2xl border border-line bg-white shadow-[0_8px_24px_rgba(18,20,16,0.12)]"
    >
      {children}
    </div>
  );
}
