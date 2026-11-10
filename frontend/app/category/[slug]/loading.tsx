export default function CategoryLoading() {
  return (
    <main
      aria-label="Loading category"
      className="mx-auto min-h-screen w-full max-w-md animate-pulse px-4 pt-6"
    >
      <div className="h-11 w-52 rounded-xl bg-line" />
      <div className="mt-5 h-14 rounded-2xl bg-lime-tint" />
      <div className="mt-4 grid grid-cols-2 gap-3">
        {Array.from({ length: 6 }, (_, index) => (
          <div key={index} className="h-56 rounded-2xl bg-line" />
        ))}
      </div>
    </main>
  );
}
