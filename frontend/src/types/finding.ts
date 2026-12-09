export interface Finding {
  name: string
  status: string
  severity?: string
  ruleId?: string | null
  explanation: string
  suggestedAction: string
}
