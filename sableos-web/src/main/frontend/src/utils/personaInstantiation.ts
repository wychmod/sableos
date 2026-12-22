export interface PersonaInstantiationSignatureInput {
  personaId: string
  agentName: string
  providerName: string
  providerModel: string
  tools: string[] | null
  description: string | null
}

/** Canonical form state used by both preview and create requests. */
export function instantiationSignature(input: PersonaInstantiationSignatureInput): string {
  return JSON.stringify({
    personaId: input.personaId.trim(),
    agentName: input.agentName.trim(),
    providerName: input.providerName.trim(),
    providerModel: input.providerModel.trim(),
    tools: input.tools === null ? null : [...input.tools],
    description: input.description?.trim() || null,
  })
}

export function previewMatches(previewSignature: string, currentSignature: string): boolean {
  return previewSignature.length > 0 && previewSignature === currentSignature
}
