export function CatalogError({ message }: { message: string }) {
  return (
    <div
      role="alert"
      className="rounded-2xl border border-line bg-white p-5 text-sm text-muted"
    >
      <p className="font-semibold text-ink">We couldn’t load the catalog.</p>
      <p className="mt-1">{message}</p>
      <p className="mt-2">Please try again in a moment.</p>
    </div>
  );
}
