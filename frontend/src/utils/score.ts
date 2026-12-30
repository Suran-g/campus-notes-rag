/** Formats a relevance score with three decimals; non-finite scores show a dash. */
export function formatScore(score: number): string {
  return Number.isFinite(score) ? score.toFixed(3) : '-'
}
