export function useReportExport({ sidebar, showMsg }) {
  /** Provide a fallback when the Clipboard API is unavailable outside HTTPS. */
  const copyToClipboard = async (text) => {
    try {
      await navigator.clipboard.writeText(text)
      return true
    } catch {
      // Continue with the fallback below.
    }
    let scratch
    try {
      scratch = document.createElement('textarea')
      scratch.value = text
      scratch.setAttribute('readonly', '')
      scratch.style.position = 'fixed'
      scratch.style.top = '0'
      scratch.style.opacity = '0'
      document.body.appendChild(scratch)
      scratch.select()
      return document.execCommand('copy')
    } catch {
      return false
    } finally {
      scratch?.remove()
    }
  }

  const copyResult = async () => {
    const content = sidebar.value.content
    if (!content) {
      showMsg('No content to copy yet', true)
      return
    }
    const label = sidebar.value.type === 'ai' ? 'Analysis results' : 'Full transcript'
    if (await copyToClipboard(content)) showMsg(`${label} copied`)
    else showMsg('Copy failed. Please select the content and copy it manually', true)
  }

  const resultFileBaseName = () => {
    const title = sidebar.value.title || ''
    const raw = title.split(' · ').slice(1).join(' · ') || title
    const cleaned = raw
      .replace(/\.[^/.]+$/, '')
      .replace(/[\\/:*?"<>|]/g, '_')
      .trim()
    return cleaned || (sidebar.value.type === 'ai' ? 'analysis' : 'transcript')
  }

  const downloadResult = () => {
    const content = sidebar.value.content
    if (!content) {
      showMsg('No content to export yet', true)
      return
    }
    const isMarkdown = sidebar.value.type === 'ai'
    const blob = new Blob([content], {
      type: isMarkdown ? 'text/markdown;charset=utf-8' : 'text/plain;charset=utf-8',
    })
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = `${resultFileBaseName()}.${isMarkdown ? 'md' : 'txt'}`
    try {
      document.body.appendChild(link)
      link.click()
    } finally {
      link.remove()
      // Defer revocation so browsers can begin downloading the content.
      setTimeout(() => URL.revokeObjectURL(url), 0)
    }
    showMsg(`Exported ${link.download}`)
  }

  return { copyResult, downloadResult }
}
