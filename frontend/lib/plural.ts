/** "1 product" / "2 products": the count with the right form of the word. Pass `many` for an irregular plural. */
export function pluralize(count: number, one: string, many: string = `${one}s`): string {
  return `${count} ${count === 1 ? one : many}`;
}
