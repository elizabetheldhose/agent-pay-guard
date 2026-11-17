export interface CategoryDto {
  id: number;
  slug: string;
  name: string;
  sortOrder: number;
}

export interface ProductListDto {
  id: number;
  slug: string;
  name: string;
  categorySlug: string;
  categoryName: string;
  unitLabel: string;
  pricePaise: number;
  mrpPaise: number | null;
  imageUrl: string | null;
  stockQty: number;
  rating: number;
  ratingCount: number;
}

export interface ProductDetailDto {
  id: number;
  slug: string;
  name: string;
  description: string;
  unitLabel: string;
  pricePaise: number;
  mrpPaise: number | null;
  imageUrl: string | null;
  stockQty: number;
  rating: number;
  ratingCount: number;
  category: { slug: string; name: string };
  seller: { name: string; verified: boolean };
}

export interface ProductPageDto {
  content: ProductListDto[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  first: boolean;
  last: boolean;
}

export class ApiError extends Error {
  constructor(
    public readonly status: number,
    message: string,
  ) {
    super(message);
    this.name = "ApiError";
  }
}

const backendUrl = (process.env.BACKEND_URL ?? "http://localhost:8080").replace(
  /\/+$/,
  "",
);

async function getJson<T>(path: string): Promise<T> {
  const response = await fetch(`${backendUrl}/api${path}`, {
    cache: "no-store",
    headers: { Accept: "application/json" },
  });

  if (!response.ok) {
    let message = `Catalog request failed (${response.status}).`;
    try {
      const problem: unknown = await response.json();
      if (
        problem &&
        typeof problem === "object" &&
        "detail" in problem &&
        typeof problem.detail === "string"
      ) {
        message = problem.detail;
      }
    } catch {
      // Keep the status-based fallback when the backend response is not JSON.
    }
    throw new ApiError(response.status, message);
  }

  return response.json() as Promise<T>;
}

export function getCategories(): Promise<CategoryDto[]> {
  return getJson<CategoryDto[]>("/categories");
}

export function getProducts(
  options: {
    category?: string;
    /** Search text (2 to 64 characters). With it, the backend ranks by relevance and ignores sort. */
    q?: string;
    sort?: "popular" | "price_asc" | "price_desc";
    page?: number;
    size?: number;
  } = {},
): Promise<ProductPageDto> {
  const query = new URLSearchParams();
  if (options.category) query.set("category", options.category);
  if (options.q) query.set("q", options.q);
  query.set("sort", options.sort ?? "popular");
  query.set("page", String(options.page ?? 0));
  query.set("size", String(options.size ?? 20));
  return getJson<ProductPageDto>(`/products?${query.toString()}`);
}

export function getProduct(slug: string): Promise<ProductDetailDto> {
  return getJson<ProductDetailDto>(`/products/${encodeURIComponent(slug)}`);
}

const inrFormatter = new Intl.NumberFormat("en-IN", {
  style: "currency",
  currency: "INR",
  maximumFractionDigits: 2,
});

export function formatPaise(paise: number): string {
  return inrFormatter.format(paise / 100);
}
