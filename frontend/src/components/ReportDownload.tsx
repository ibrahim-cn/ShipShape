import { useState } from 'react'
import { reportBlob, type ReportSource } from '../utils/reportExport'
import { Icon } from './ui'

export default function ReportDownload({ source }: { source: ReportSource }) {
  const [error, setError] = useState('')

  function download() {
    setError('')
    let blob: Blob
    try {
      blob = reportBlob(source)
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'The report could not be created.')
      return
    }
    const url = URL.createObjectURL(blob)
    const anchor = document.createElement('a')
    anchor.href = url
    anchor.download = `shipshape-${source.type}-report.json`
    document.body.append(anchor)
    anchor.click()
    anchor.remove()
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }

  return <div className="report-download">
    {error && <p className="field-error" role="alert">{error}</p>}
    <button className="button button-secondary" type="button" onClick={download}><Icon name="download" /> Download JSON report</button>
  </div>
}
