export function getReferenceSources(references) {
  if (!Array.isArray(references)) return []

  const sources = new Set()
  for (const reference of references) {
    const source = reference?.source
    if (typeof source === 'string' && source.trim()) sources.add(source)
  }
  return [...sources]
}
