export default function ProductLoading() {
  return (
    <main
      aria-label="Loading product"
      className="mx-auto min-h-screen w-full max-w-md animate-pulse px-4 pt-5 sm:px-5"
    >
      <div className="flex justify-between">
        <div className="size-11 rounded-full bg-line" />
        <div className="size-11 rounded-full bg-line" />
      </div>
      <div className="mt-4 aspect-square rounded-[28px] bg-lime-tint" />
      <div className="mt-5 h-4 w-40 rounded bg-line" />
      <div className="mt-3 h-8 w-64 rounded-lg bg-line" />
      <div className="mt-3 h-7 w-32 rounded-lg bg-line" />
      <div className="mt-4 flex gap-2">
        <div className="h-9 w-28 rounded-full bg-line" />
        <div className="h-9 w-20 rounded-full bg-line" />
      </div>
      <div className="mt-6 h-20 rounded-xl bg-line" />
    </main>
  );
}
