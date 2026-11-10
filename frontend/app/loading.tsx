export default function Loading() {
  return (
    <main
      aria-label="Loading Limely catalog"
      className="mx-auto min-h-screen w-full max-w-md animate-pulse px-4 pb-28 pt-6 sm:px-5"
    >
      <div className="h-9 w-28 rounded-lg bg-line" />
      <div className="mt-6 h-12 rounded-2xl bg-line" />
      <div className="mt-5 h-44 rounded-[26px] bg-lime-tint" />
      <div className="mt-8 h-7 w-48 rounded bg-line" />
      <div className="mt-4 grid grid-cols-4 gap-2">
        {Array.from({ length: 8 }, (_, index) => (
          <div key={index} className="h-24 rounded-2xl bg-line" />
        ))}
      </div>
      <div className="mt-8 h-7 w-40 rounded bg-line" />
      <div className="mt-4 flex gap-3">
        {Array.from({ length: 3 }, (_, index) => (
          <div
            key={index}
            className="h-52 w-[148px] shrink-0 rounded-2xl bg-line"
          />
        ))}
      </div>
    </main>
  );
}
