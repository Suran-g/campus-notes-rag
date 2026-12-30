/** Number of bytes the value occupies once encoded as UTF-8. */
export function utf8ByteLength(value: string): number {
  return new TextEncoder().encode(value).length
}
