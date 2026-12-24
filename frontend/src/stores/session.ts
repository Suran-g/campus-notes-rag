/**
 * Session-scoped state registry.
 *
 * Pinia stores outlive the views that use them, so anything a user-specific
 * store keeps (note bodies, chat history, file lists...) survives a logout
 * unless it is cleared explicitly. Stores that hold user data register a reset
 * handler here; `auth.logout()` runs all of them so the next account starts
 * from an empty workspace and never sees the previous user's content.
 */
type SessionResetHandler = () => void

const handlers = new Set<SessionResetHandler>()

export function registerSessionReset(handler: SessionResetHandler): () => void {
  handlers.add(handler)
  return () => {
    handlers.delete(handler)
  }
}

export function resetSessionState(): void {
  for (const handler of [...handlers]) handler()
}
