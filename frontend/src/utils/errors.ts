/**
 * Turns an unknown thrown value into a user-visible message: Errors keep their
 * own message, anything else falls back to the caller's context-specific text.
 */
export function toErrorMessage(error: unknown, fallback: string): string {
  return error instanceof Error ? error.message : fallback
}
