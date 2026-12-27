// Rebuilds Blip's bundled vendor and Bluetooth lookup tables from the published source files.
//
//   node tools/build-decoder-data.mjs <manuf> <company_identifiers.yaml> <service_uuids.yaml> \
//        <member_uuids.yaml> <appearance_values.yaml>
//
// Output goes to app/src/main/assets/decoders. See the README for where to get the sources.
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const [manufPath, companyPath, servicePath, memberPath, appearancePath] = process.argv.slice(2)
if (!appearancePath) {
  console.error('Expected 5 paths: manuf, company_identifiers, service_uuids, member_uuids, appearance_values')
  process.exit(1)
}

const out = join(dirname(fileURLToPath(import.meta.url)), '..', 'app', 'src', 'main', 'assets', 'decoders')
mkdirSync(out, { recursive: true })

// These strings come from outside the project, so keep them to one short, printable line.
const clean = (text) => text.replace(/[\u0000-\u001f\u007f]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 96)

function yamlValue(raw) {
  const text = raw.trim()
  if (text.startsWith("'") && text.endsWith("'")) return text.slice(1, -1).replaceAll("''", "'")
  if (text.startsWith('"') && text.endsWith('"')) return text.slice(1, -1).replaceAll('\\"', '"')
  return text
}

function pairs(path, key) {
  const result = new Map()
  let current = null
  for (const line of readFileSync(path, 'utf8').split(/\r?\n/)) {
    const id = line.match(new RegExp(`^\\s*-\\s*${key}:\\s*0x([0-9a-fA-F]+)`))
    if (id) current = parseInt(id[1], 16)
    const name = line.match(/^\s*name:\s*(.+)$/)
    if (name && current !== null) {
      if (!result.has(current)) result.set(current, clean(yamlValue(name[1])))
      current = null
    }
  }
  return result
}

const hex4 = (value) => value.toString(16).toUpperCase().padStart(4, '0')
const tsv = (map) => [...map.entries()].sort((a, b) => a[0] - b[0]).map(([k, v]) => `${hex4(k)}\t${v}`).join('\n') + '\n'

const companies = pairs(companyPath, 'value')
writeFileSync(join(out, 'companies.tsv'), tsv(companies))

const uuids = pairs(servicePath, 'uuid')
for (const [id, name] of pairs(memberPath, 'uuid')) if (!uuids.has(id)) uuids.set(id, name)
writeFileSync(join(out, 'uuids.tsv'), tsv(uuids))

// Appearance value = category << 6 | subcategory.
const appearance = new Map()
let category = null
for (const line of readFileSync(appearancePath, 'utf8').split(/\r?\n/)) {
  const cat = line.match(/^\s*-\s*category:\s*0x([0-9a-fA-F]+)/)
  const sub = line.match(/^\s*-\s*value:\s*0x([0-9a-fA-F]+)/)
  const name = line.match(/^\s*name:\s*(.+)$/)
  if (cat) {
    category = { base: parseInt(cat[1], 16) << 6, value: parseInt(cat[1], 16) << 6 }
  } else if (sub && category) {
    category.value = category.base | parseInt(sub[1], 16)
  } else if (name && category) {
    appearance.set(category.value, clean(yamlValue(name[1])))
  }
}
writeFileSync(join(out, 'appearance.tsv'), tsv(appearance))

// oui.bin (big-endian): 'BOUI', nameCount, blobLength, offsets[nameCount + 1], UTF-8 name blob,
// then for 24, 28 and 36-bit prefixes: count, sorted int64 keys[count], int32 nameIndex[count].
const names = new Map()
const widths = { 24: [], 28: [], 36: [] }
for (const line of readFileSync(manufPath, 'utf8').split(/\r?\n/)) {
  if (!line || line.startsWith('#')) continue
  const [prefix, short, full] = line.split('\t')
  if (!prefix || !short) continue
  const [address, maskText] = prefix.trim().split('/')
  const mask = maskText ? Number(maskText) : 24
  if (!widths[mask]) continue
  const digits = address.replaceAll(':', '').replaceAll('-', '')
  if (!/^[0-9a-fA-F]+$/.test(digits)) continue
  const bits = digits.length * 4
  if (bits < mask) continue
  const key = BigInt(`0x${digits}`) >> BigInt(bits - mask)
  const name = clean(full || short)
  if (!name) continue
  if (!names.has(name)) names.set(name, names.size)
  widths[mask].push([key, names.get(name)])
}

const nameBuffers = [...names.keys()].map((name) => Buffer.from(name, 'utf8'))
const blobLength = nameBuffers.reduce((sum, buffer) => sum + buffer.length, 0)
const entryCount = widths[24].length + widths[28].length + widths[36].length
const size = 12 + (nameBuffers.length + 1) * 4 + blobLength + 3 * 4 + entryCount * 12
const bin = Buffer.alloc(size)
let at = bin.write('BOUI', 0, 'latin1')
at = bin.writeUInt32BE(nameBuffers.length, at)
at = bin.writeUInt32BE(blobLength, at)
let offset = 0
for (const buffer of nameBuffers) {
  at = bin.writeUInt32BE(offset, at)
  offset += buffer.length
}
at = bin.writeUInt32BE(offset, at)
for (const buffer of nameBuffers) at += buffer.copy(bin, at)
for (const width of [24, 28, 36]) {
  const entries = widths[width].sort((a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0))
  at = bin.writeUInt32BE(entries.length, at)
  for (const [key] of entries) at = bin.writeBigInt64BE(key, at)
  for (const [, index] of entries) at = bin.writeInt32BE(index, at)
}
writeFileSync(join(out, 'oui.bin'), bin)

console.log(JSON.stringify({
  companies: companies.size,
  uuids: uuids.size,
  appearance: appearance.size,
  oui24: widths[24].length,
  oui28: widths[28].length,
  oui36: widths[36].length,
  vendorNames: names.size,
  ouiBytes: size,
}))
