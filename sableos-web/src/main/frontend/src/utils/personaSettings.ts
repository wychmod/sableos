export function cloneRecommendedSettings(
  settings: Record<string, unknown>,
): Record<string, unknown> {
  return structuredClone(settings)
}

/**
 * Preserve every existing setting and only overlay settings managed by the form.
 * A null update removes that managed key (the user explicitly cleared it).
 */
export function mergeRecommendedSettings(
  original: Record<string, unknown>,
  updates: Record<string, unknown | null>,
): Record<string, unknown> {
  const merged = cloneRecommendedSettings(original)
  for (const [key, value] of Object.entries(updates)) {
    if (value === null) {
      delete merged[key]
    } else {
      merged[key] = structuredClone(value)
    }
  }
  return merged
}
