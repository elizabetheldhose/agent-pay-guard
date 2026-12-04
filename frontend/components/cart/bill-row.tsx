/** One line of a bill: a muted label (optionally with an ⓘ) and its amount. Used inside a <dl>. */
export function BillRow({
  label,
  info,
  children,
}: {
  label: string;
  info?: React.ReactNode;
  children: React.ReactNode;
}) {
  return (
    <div className="flex items-center justify-between text-ink">
      <dt className="flex items-center gap-0.5 text-muted">
        {label}
        {info}
      </dt>
      <dd>{children}</dd>
    </div>
  );
}
