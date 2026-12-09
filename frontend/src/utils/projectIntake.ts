import type { ProjectUpload } from '../types/projectAnalysis'

export const FILE_LIMIT = 200
export const FILE_BYTES = 512_000
export const TOTAL_BYTES = 5_000_000
export const ZIP_BYTES = 1_000_000
export const NAME_LIMIT = 120

const CONTROL_CHAR = /[\x00-\x1f\x7f]/
// Match the existing Java String.trim / isBlank intake and browser multipart filename escaping.
const javaTrim = (value: string) => value.replace(/^[\x00-\x20]+|[\x00-\x20]+$/g, '')
const JAVA_BLANK = /^[\x09-\x0d\x1c-\x20\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]*$/

export function projectName(value: string) {
  const name = JAVA_BLANK.test(value) ? '' : javaTrim(value)
  return name.length > NAME_LIMIT || CONTROL_CHAR.test(name) ? null : name
}

export function validateFiles(files: readonly ProjectUpload[], nameInput: string):
  { uploads: ProjectUpload[]; name: string } | { error: string } {
  if (files.length === 0 || files.length > FILE_LIMIT) return { error: 'Select between 1 and 200 project files.' }
  const oversizedIndex = files.findIndex(({ file }) => file.size > FILE_BYTES)
  if (oversizedIndex >= 0) return { error: `File ${oversizedIndex + 1} exceeds the 512,000-byte limit.` }
  if (files.reduce((total, { file }) => total + file.size, 0) > TOTAL_BYTES) {
    return { error: 'The selected files exceed 5,000,000 bytes in total.' }
  }
  const name = projectName(nameInput)
  if (name === null) return { error: 'Use at most 120 characters and no control characters in the project name.' }
  const uploads: ProjectUpload[] = []
  const paths = new Set<string>()
  for (const [index, { file, path: rawPath }] of files.entries()) {
    const path = javaTrim(rawPath).replaceAll('\\', '/').replaceAll('"', '%22').replace(/^(?:\.\/)+/, '')
    if (path.length > 500 || /^(?:\/|[A-Za-z]:)/.test(path) || CONTROL_CHAR.test(path)
        || path.split('/').some((part) => part.length > 255 || JAVA_BLANK.test(part) || part === '.' || part === '..')) {
      return { error: `File ${index + 1}: use a relative path of at most 500 characters, with non-empty segments of at most 255 characters. Absolute paths, dot segments and control characters are not allowed.` }
    }
    if (paths.has(path)) return { error: `File ${index + 1} duplicates another uploaded path.` }
    paths.add(path)
    // Keep a leading space after ./ when Java trims the part filename.
    uploads.push({ file, path: path.startsWith(' ') ? `./${path}` : path })
  }
  return { uploads, name }
}
