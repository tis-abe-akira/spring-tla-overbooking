#!/usr/bin/env node
/**
 * Deterministic TLA+ / Java / UI spec extractor, drift checker, and human-freeze verifier.
 *
 * Commands:
 *   node scripts/spec-tool.mjs extract
 *   node scripts/spec-tool.mjs hash <file1,file2,...>
 *   node scripts/spec-tool.mjs check [--dir docs/spec] [--verify-freeze-unchanged]
 *   node scripts/spec-tool.mjs confirm-freeze <freeze-id> [--dir docs/spec]
 */
import { execFileSync } from 'node:child_process'
import crypto from 'node:crypto'
import fs from 'node:fs'
import path from 'node:path'

const ROOT = process.cwd()

function toPosix(filePath) {
  return filePath.split(path.sep).join('/')
}

function listFilesRecursive(dir, predicate) {
  if (!fs.existsSync(dir)) return []
  const results = []
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name)
    if (entry.isDirectory()) {
      results.push(...listFilesRecursive(full, predicate))
    } else if (predicate(full)) {
      results.push(full)
    }
  }
  return results.sort()
}

function normalizePathList(raw) {
  return raw
    .split(',')
    .map((item) => item.trim())
    .filter((item) => item.length > 0)
}

/**
 * Computes a deterministic 12-hex-char SHA-256 hash over the normalized contents
 * of the watched files (sorted by path so order in `watches="..."` doesn't matter).
 */
export function computeWatchesHash(watchedPaths, rootDir = ROOT) {
  const uniqueSorted = [...new Set(watchedPaths)].sort()
  const missing = []
  const hasher = crypto.createHash('sha256')
  for (const relPath of uniqueSorted) {
    const absPath = path.resolve(rootDir, relPath)
    if (!fs.existsSync(absPath) || !fs.statSync(absPath).isFile()) {
      missing.push(relPath)
      continue
    }
    const content = fs.readFileSync(absPath, 'utf8').replace(/\r\n/g, '\n')
    hasher.update(`FILE:${relPath}\n`)
    hasher.update(content)
    hasher.update('\n---END-FILE---\n')
  }
  if (missing.length > 0) {
    return { ok: false, missing }
  }
  return { ok: true, hash: hasher.digest('hex').slice(0, 12), files: uniqueSorted }
}

function hashSingleFile(relFile, rootDir = ROOT) {
  const result = computeWatchesHash([relFile], rootDir)
  return result.ok ? result.hash : null
}

function readRelFile(relFile, rootDir = ROOT) {
  const absPath = path.resolve(rootDir, relFile)
  if (!fs.existsSync(absPath) || !fs.statSync(absPath).isFile()) {
    return null
  }
  return fs.readFileSync(absPath, 'utf8').replace(/\r\n/g, '\n')
}

function parseAttributes(raw) {
  const attrs = {}
  const attrRegex = /([a-zA-Z0-9_-]+)\s*=\s*"([^"]*)"/g
  let match
  while ((match = attrRegex.exec(raw)) !== null) {
    attrs[match[1]] = match[2]
  }
  return attrs
}

/**
 * Masks the interior of Markdown fenced code blocks (``` or ~~~) with spaces
 * while preserving newlines and exact character offsets so documentation
 * examples of `human-freeze` or `spec-meta` comments are never parsed as live tags.
 */
function maskFencedCodeBlocks(text) {
  const lines = text.split('\n')
  let activeFence = null
  const masked = lines.map((line) => {
    const fenceMatch = /^\s*(`{3,}|~{3,})/.exec(line)
    if (activeFence === null) {
      if (fenceMatch) {
        activeFence = fenceMatch[1][0]
        return ' '.repeat(line.length)
      }
      return line
    }
    if (fenceMatch && fenceMatch[1][0] === activeFence) {
      activeFence = null
    }
    return ' '.repeat(line.length)
  })
  return masked.join('\n')
}

/**
 * Parses `<!-- spec-meta: ... -->` and `<!-- human-freeze:start ... --> ... <!-- human-freeze:end -->`
 * blocks from a markdown string (ignoring fenced code blocks).
 */
export function parseSpecMarkdown(content, relFile) {
  const normalized = content.replace(/\r\n/g, '\n')
  const scannable = maskFencedCodeBlocks(normalized)
  const errors = []

  // 1. Parse spec-meta comments
  const metas = []
  const metaRegex = /<!--\s*spec-meta:\s*([\s\S]*?)-->/g
  let metaMatch
  while ((metaMatch = metaRegex.exec(scannable)) !== null) {
    const attrs = parseAttributes(metaMatch[1])
    metas.push({
      file: relFile,
      watches: normalizePathList(attrs.watches ?? ''),
      snapshotHash: attrs['snapshot-hash'] ?? '',
      raw: metaMatch[0],
    })
  }

  // 2. Parse human-freeze blocks sequentially to detect nesting / unclosed / orphan end tags
  const tokenRegex = /<!--\s*human-freeze:(start|end)([\s\S]*?)-->/g
  const freezes = []
  let openBlock = null
  let tokenMatch

  while ((tokenMatch = tokenRegex.exec(scannable)) !== null) {
    const kind = tokenMatch[1]
    const attrText = tokenMatch[2]
    const tokenStart = tokenMatch.index
    const tokenEnd = tokenMatch.index + tokenMatch[0].length
    const lineNo = normalized.slice(0, tokenStart).split('\n').length

    if (kind === 'start') {
      if (openBlock !== null) {
        errors.push({
          code: 'SYNTAX_ERROR',
          file: relFile,
          line: lineNo,
          message: `Nested human-freeze:start while block "${openBlock.id || '(no id)'}" is still open`,
        })
        continue
      }
      const attrs = parseAttributes(attrText)
      openBlock = {
        file: relFile,
        line: lineNo,
        id: attrs.id ?? '',
        watches: normalizePathList(attrs.watches ?? ''),
        verifiedHash: attrs['verified-hash'] ?? '',
        startTagStart: tokenStart,
        startTagEnd: tokenEnd,
        startTagRaw: tokenMatch[0],
      }
    } else {
      if (openBlock === null) {
        errors.push({
          code: 'SYNTAX_ERROR',
          file: relFile,
          line: lineNo,
          message: 'Unexpected human-freeze:end without a matching human-freeze:start',
        })
        continue
      }
      const body = normalized.slice(openBlock.startTagEnd, tokenStart)
      freezes.push({
        ...openBlock,
        endTagStart: tokenStart,
        endTagEnd: tokenEnd,
        body,
      })
      openBlock = null
    }
  }

  if (openBlock !== null) {
    errors.push({
      code: 'SYNTAX_ERROR',
      file: relFile,
      line: openBlock.line,
      message: `Unclosed human-freeze:start block "${openBlock.id || '(no id)'}"`,
    })
  }

  return { metas, freezes, errors }
}

// --- TLA+ extractors ---

function extractTlaSpec(absFile) {
  const relFile = toPosix(path.relative(ROOT, absFile))
  const content = readRelFile(relFile)
  const moduleMatch = /^-+\s*MODULE\s+([A-Za-z0-9_]+)\s*-+/m.exec(content)

  const constBlockMatch =
    /^[ \t]*CONSTANTS?\b([\s\S]*?)(?=\n[ \t]*\n|\n[ \t]*(?:VARIABLES?|ASSUME|EXTENDS|[A-Za-z0-9_]+\s*==))/m.exec(
      content,
    )
  const constants = constBlockMatch
    ? constBlockMatch[1]
        .replace(/\\\*.*$/gm, '')
        .split(',')
        .map((s) => s.trim())
        .filter(Boolean)
    : []

  const derivedDefinitions = {}
  for (const name of ['MaxAllowed', 'Tiers', 'Outcomes']) {
    const defMatch = new RegExp(`^${name}\\s*==\\s*(.+)$`, 'm').exec(content)
    if (defMatch) {
      derivedDefinitions[name] = defMatch[1].trim()
    }
  }

  const varBlockMatch = /^[ \t]*VARIABLES?\b([\s\S]*?)(?=\n[ \t]*\n)/m.exec(content)
  const variables = varBlockMatch
    ? varBlockMatch[1]
        .replace(/\\\*.*$/gm, '')
        .split(',')
        .map((s) => s.trim())
        .filter(Boolean)
    : []

  return {
    file: relFile,
    hash: hashSingleFile(relFile),
    module: moduleMatch ? moduleMatch[1] : null,
    constants,
    derivedDefinitions,
    variables,
  }
}

function extractTlaConfig(absFile) {
  const relFile = toPosix(path.relative(ROOT, absFile))
  const content = readRelFile(relFile)
  let section = null
  let specification = null
  const constants = {}
  const invariants = []
  const properties = []

  for (const rawLine of content.split('\n')) {
    const line = rawLine.replace(/\\\*.*$/, '').trim()
    if (!line) continue

    const specMatch = /^SPECIFICATION\s+(\S+)$/.exec(line)
    if (specMatch) {
      specification = specMatch[1]
      section = null
      continue
    }
    if (/^CONSTANTS?$/.test(line)) {
      section = 'CONSTANTS'
      continue
    }
    if (/^INVARIANTS?$/.test(line)) {
      section = 'INVARIANTS'
      continue
    }
    if (/^PROPERTIES$/.test(line)) {
      section = 'PROPERTIES'
      continue
    }

    if (section === 'CONSTANTS') {
      const assignMatch = /^([A-Za-z0-9_]+)\s*(?:<-|=)\s*(.+)$/.exec(line)
      if (assignMatch) {
        constants[assignMatch[1]] = assignMatch[2].trim()
      }
    } else if (section === 'INVARIANTS') {
      invariants.push(line)
    } else if (section === 'PROPERTIES') {
      properties.push(line)
    }
  }

  return {
    file: relFile,
    hash: hashSingleFile(relFile),
    specification,
    constants,
    invariants,
    properties,
  }
}

// --- Java extractors ---

function extractSimpleJavaEnum(relFile) {
  const content = readRelFile(relFile)
  if (content === null) return null
  const enumMatch = /public\s+enum\s+([A-Za-z0-9_]+)\s*\{([\s\S]*?)(?:;|\})/.exec(content)
  const constants = enumMatch
    ? enumMatch[2]
        .split(',')
        .map((item) => item.trim())
        .filter((item) => /^[A-Z0-9_]+$/.test(item))
    : []
  return {
    file: relFile,
    hash: hashSingleFile(relFile),
    name: enumMatch ? enumMatch[1] : path.basename(relFile, '.java'),
    constants,
  }
}

function extractErrorCodes(relFile) {
  const content = readRelFile(relFile)
  if (content === null) return null
  const entries = []
  const entryRegex =
    /([A-Z0-9_]+)\s*\(\s*"([^"]+)"\s*,\s*HttpStatus\.([A-Z0-9_]+)\s*,\s*URI\.create\(\s*"([^"]+)"\s*\)\s*,\s*"([^"]+)"\s*,\s*Level\.([A-Z0-9_]+)\s*\)/g
  let match
  while ((match = entryRegex.exec(content)) !== null) {
    entries.push({
      constant: match[1],
      code: match[2],
      httpStatus: match[3],
      problemType: match[4],
      messageKey: match[5],
      logLevel: match[6],
    })
  }
  return {
    file: relFile,
    hash: hashSingleFile(relFile),
    entries,
  }
}

function extractLogEvents(relFile) {
  const content = readRelFile(relFile)
  if (content === null) return null
  const entries = []
  const entryRegex =
    /([A-Z0-9_]+)\s*\(\s*"([^"]+)"\s*,\s*LogScope\.([A-Z0-9_]+)\s*,\s*Level\.([A-Z0-9_]+)\s*,\s*Set\.of\(([\s\S]*?)\)\s*\)/g
  let match
  while ((match = entryRegex.exec(content)) !== null) {
    const requiredFields = [...match[5].matchAll(/"([^"]+)"/g)].map((m) => m[1])
    entries.push({
      constant: match[1],
      eventName: match[2],
      scope: match[3],
      defaultLevel: match[4],
      requiredFieldsCount: requiredFields.length,
      requiredFields,
    })
  }
  return {
    file: relFile,
    hash: hashSingleFile(relFile),
    entries,
  }
}

function collapseWhitespace(text) {
  return text.replace(/\s+/g, ' ').trim()
}

function extractPublicMethods(relFile) {
  const content = readRelFile(relFile)
  if (content === null) return null
  const methods = []
  const methodRegex =
    /^[ ]{4}public\s+(?:(static)\s+)?(?:(<[^>{;]+>)\s+)?([A-Za-z0-9_<>.,?[\]\s]+?)\s+([a-z][A-Za-z0-9_]*)\s*\(([^)]*)\)(?:\s+throws\s+[^{]+)?\s*\{/gm
  let match
  while ((match = methodRegex.exec(content)) !== null) {
    const isStatic = Boolean(match[1])
    const typeParams = match[2] ? collapseWhitespace(match[2]) : null
    const returnType = collapseWhitespace(match[3])
    const name = match[4]
    const params = collapseWhitespace(match[5])
    methods.push({
      name,
      isStatic,
      ...(typeParams ? { typeParams } : {}),
      returnType,
      params,
      signature: `${isStatic ? 'static ' : ''}${typeParams ? `${typeParams} ` : ''}${returnType} ${name}(${params})`,
    })
  }
  return {
    file: relFile,
    hash: hashSingleFile(relFile),
    methods,
  }
}

function extractControllerEndpoints(relFile) {
  const content = readRelFile(relFile)
  if (content === null) return null
  const baseMatch = /@RequestMapping\(\s*"([^"]*)"\s*\)/.exec(content)
  const basePath = baseMatch ? baseMatch[1] : ''
  const endpoints = []
  const endpointRegex =
    /@(Get|Post|Put|Patch|Delete)Mapping(?:\(\s*"([^"]*)"\s*\))?\s*\n\s*public\s+([\s\S]*?)\s+([a-z][A-Za-z0-9_]*)\s*\(/g
  let match
  while ((match = endpointRegex.exec(content)) !== null) {
    const httpMethod = match[1].toUpperCase()
    const subPath = match[2] ?? ''
    const returnType = collapseWhitespace(match[3])
    const methodName = match[4]
    endpoints.push({
      httpMethod,
      path: `${basePath}${subPath}`,
      methodName,
      returnType,
    })
  }
  return {
    file: relFile,
    hash: hashSingleFile(relFile),
    basePath,
    endpoints,
  }
}

function extractApplicationYaml(relFile) {
  const content = readRelFile(relFile)
  if (content === null) return null
  const portMatch = /^\s*port:\s*(\d+)/m.exec(content)
  const maxOvertakesMatch = /^\s*max-overtakes:\s*(\d+)/m.exec(content)
  const maxConcurrentMatch = /^\s*max-concurrent-commits:\s*(\d+)/m.exec(content)
  const maxCasRetriesMatch = /^\s*max-cas-retries:\s*(\d+)/m.exec(content)
  return {
    file: relFile,
    hash: hashSingleFile(relFile),
    serverPort: portMatch ? Number(portMatch[1]) : null,
    labGuarded: {
      maxOvertakes: maxOvertakesMatch ? Number(maxOvertakesMatch[1]) : null,
      maxConcurrentCommits: maxConcurrentMatch ? Number(maxConcurrentMatch[1]) : null,
      maxCasRetries: maxCasRetriesMatch ? Number(maxCasRetriesMatch[1]) : null,
    },
  }
}

function extractDataSql(relFile) {
  const content = readRelFile(relFile)
  if (content === null) return null
  const valuesMatch =
    /VALUES\s*\(\s*(\d+)\s*,\s*'([^']*)'\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*\)/i.exec(
      content,
    )
  return {
    file: relFile,
    hash: hashSingleFile(relFile),
    initialEvent: valuesMatch
      ? {
          id: Number(valuesMatch[1]),
          name: valuesMatch[2],
          capacity: Number(valuesMatch[3]),
          overbookingLimit: Number(valuesMatch[4]),
          reservedCount: Number(valuesMatch[5]),
          version: Number(valuesMatch[6]),
        }
      : null,
  }
}

function extractPropertiesFile(relFile) {
  const content = readRelFile(relFile)
  if (content === null) return null
  const messages = {}
  for (const rawLine of content.split('\n')) {
    const line = rawLine.trim()
    if (!line || line.startsWith('#') || line.startsWith('!')) continue
    const eqIdx = line.indexOf('=')
    if (eqIdx === -1) continue
    const key = line.slice(0, eqIdx).trim()
    const value = line.slice(eqIdx + 1).trim()
    messages[key] = value
  }
  return {
    file: relFile,
    hash: hashSingleFile(relFile),
    messages,
  }
}

function extractJavaTests(absFile) {
  const relFile = toPosix(path.relative(ROOT, absFile))
  const content = readRelFile(relFile)
  const classMatch = /\bclass\s+([A-Za-z0-9_]+)/.exec(content)
  const propertyMethods = []
  const testMethods = []

  const methodRegex =
    /@(Property|Test)\b(?:\s*@[A-Za-z0-9_]+(?:\([^)]*\))?)*\s*(?:public\s+)?void\s+([A-Za-z0-9_]+)\s*\(/g
  let match
  while ((match = methodRegex.exec(content)) !== null) {
    if (match[1] === 'Property') {
      propertyMethods.push(match[2])
    } else {
      testMethods.push(match[2])
    }
  }

  return {
    file: relFile,
    hash: hashSingleFile(relFile),
    className: classMatch ? classMatch[1] : path.basename(relFile, '.java'),
    propertyMethods,
    testMethods,
  }
}

// --- Frontend extractors ---

function extractUnionLiteralType(content, typeName) {
  const match = new RegExp(`export\\s+type\\s+${typeName}\\s*=\\s*([^;]+);`).exec(content)
  if (!match) return []
  return [...match[1].matchAll(/'([^']+)'/g)].map((m) => m[1])
}

function extractOverbookingTs(relFile) {
  const content = readRelFile(relFile)
  if (content === null) return null

  const viewModes = extractUnionLiteralType(content, 'ViewMode')
  const applicantTiers = extractUnionLiteralType(content, 'ApplicantTier')
  const simulationOutcomes = extractUnionLiteralType(content, 'SimulationOutcome')

  const backendsBlockMatch =
    /export\s+const\s+BACKENDS\s*=\s*\{([\s\S]*?)\}\s*as\s+const/.exec(content)
  const backends = {}
  if (backendsBlockMatch) {
    const entryRegex = /\b(naive|guarded)\s*:\s*\{([\s\S]*?)\n\s*\}/g
    let entryMatch
    while ((entryMatch = entryRegex.exec(backendsBlockMatch[1])) !== null) {
      const key = entryMatch[1]
      const body = entryMatch[2]
      const getString = (prop) => {
        const m = new RegExp(`${prop}\\s*:\\s*'([^']*)'`).exec(body)
        if (m) return m[1]
        const multi = new RegExp(`${prop}\\s*:\\s*\\n\\s*'([^']*)'`).exec(body)
        return multi ? multi[1] : null
      }
      const portMatch = /port\s*:\s*(\d+)/.exec(body)
      backends[key] = {
        target: getString('target'),
        label: getString('label'),
        shortLabel: getString('shortLabel'),
        port: portMatch ? Number(portMatch[1]) : null,
        basePath: getString('basePath'),
        mechanism: getString('mechanism'),
        guardSummary: getString('guardSummary'),
        startCommand: getString('startCommand'),
      }
    }
  }

  const exportedFunctions = [
    ...content.matchAll(/export\s+function\s+([A-Za-z0-9_]+)/g),
  ].map((m) => m[1])

  return {
    file: relFile,
    hash: hashSingleFile(relFile),
    viewModes,
    applicantTiers,
    simulationOutcomes,
    backends,
    exportedFunctions,
  }
}

function extractFrontendComponent(absFile) {
  const relFile = toPosix(path.relative(ROOT, absFile))
  const content = readRelFile(relFile)
  const exportedComponents = [
    ...content.matchAll(/export\s+(?:function|const)\s+([A-Z][A-Za-z0-9_]*)/g),
  ].map((m) => m[1])

  const entry = {
    file: relFile,
    hash: hashSingleFile(relFile),
    exportedComponents,
  }

  const tabsMatch = /const\s+TABS\s*(?::[^=]+)?=\s*\[([\s\S]*?)\];/.exec(content)
  if (tabsMatch) {
    entry.tabs = [
      ...tabsMatch[1].matchAll(/\{\s*id:\s*'([^']+)'\s*,\s*label:\s*'([^']+)'\s*\}/g),
    ].map((m) => ({ id: m[1], label: m[2] }))
  }

  return entry
}

function cmdExtract() {
  const tlaSpecFiles = listFilesRecursive(path.join(ROOT, 'spec'), (f) => f.endsWith('.tla'))
  const tlaCfgFiles = listFilesRecursive(path.join(ROOT, 'spec'), (f) => f.endsWith('.cfg'))

  const javaBase = 'backend-guarded/src/main/java/com/example/overbooking/guarded'
  const javaResBase = 'backend-guarded/src/main/resources'
  const javaTestFiles = listFilesRecursive(
    path.join(ROOT, 'backend-guarded/src/test/java'),
    (f) => f.endsWith('.java'),
  )

  const componentFiles = listFilesRecursive(
    path.join(ROOT, 'frontend/src/components'),
    (f) => f.endsWith('.tsx') && !f.endsWith('.test.tsx'),
  )

  const summary = {
    tla: {
      specs: tlaSpecFiles.map(extractTlaSpec),
      configs: tlaCfgFiles.map(extractTlaConfig),
    },
    java: {
      enums: {
        applicantTier: extractSimpleJavaEnum(`${javaBase}/domain/ApplicantTier.java`),
        admissionReason: extractSimpleJavaEnum(`${javaBase}/domain/AdmissionReason.java`),
        errorCodes: extractErrorCodes(`${javaBase}/exception/OverbookingErrorCode.java`),
        logEvents: extractLogEvents(`${javaBase}/logging/OverbookingLogEvent.java`),
      },
      domainAndServices: {
        overbookingPolicy: extractPublicMethods(`${javaBase}/domain/OverbookingPolicy.java`),
        priorityScheduler: extractPublicMethods(`${javaBase}/domain/PriorityScheduler.java`),
        priorityAdmissionQueue: extractPublicMethods(
          `${javaBase}/service/PriorityAdmissionQueue.java`,
        ),
        reservationCommitter: extractPublicMethods(
          `${javaBase}/service/ReservationCommitter.java`,
        ),
      },
      api: extractControllerEndpoints(`${javaBase}/controller/EventController.java`),
      config: {
        applicationYml: extractApplicationYaml(`${javaResBase}/application.yml`),
        dataSql: extractDataSql(`${javaResBase}/data.sql`),
        messagesJa: extractPropertiesFile(`${javaResBase}/messages.properties`),
      },
      tests: javaTestFiles.map(extractJavaTests),
    },
    frontend: {
      overbooking: extractOverbookingTs('frontend/src/lib/overbooking.ts'),
      components: componentFiles.map(extractFrontendComponent),
    },
  }

  console.log(JSON.stringify(summary, null, 2))
}

function cmdHash(args) {
  const raw = args[0]
  if (!raw) {
    console.error('Usage: node scripts/spec-tool.mjs hash <file1,file2,...>')
    process.exit(2)
  }
  const paths = normalizePathList(raw)
  const result = computeWatchesHash(paths)
  if (!result.ok) {
    console.error(`Missing watched files: ${result.missing.join(', ')}`)
    process.exit(1)
  }
  console.log(result.hash)
}

function readFileAtGitHead(relFile) {
  try {
    return execFileSync('git', ['show', `HEAD:${relFile}`], {
      cwd: ROOT,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    })
  } catch {
    return null
  }
}

export function runCheck({
  specDir = 'docs/spec',
  verifyFreezeUnchanged = false,
  rootDir = ROOT,
} = {}) {
  const absSpecDir = path.resolve(rootDir, specDir)
  const mdFiles = listFilesRecursive(absSpecDir, (f) => f.endsWith('.md'))
  const issues = []
  const seenFreezeIds = new Map()
  let checkedMetas = 0
  let checkedFreezes = 0

  for (const absFile of mdFiles) {
    const relFile = toPosix(path.relative(rootDir, absFile))
    const content = fs.readFileSync(absFile, 'utf8')
    const parsed = parseSpecMarkdown(content, relFile)

    for (const err of parsed.errors) {
      issues.push(err)
    }

    for (const meta of parsed.metas) {
      checkedMetas += 1
      if (meta.watches.length === 0) {
        issues.push({
          code: 'INVALID_META',
          file: relFile,
          message: 'spec-meta is missing non-empty watches="..."',
        })
        continue
      }
      const computed = computeWatchesHash(meta.watches, rootDir)
      if (!computed.ok) {
        issues.push({
          code: 'MISSING_WATCHED_FILE',
          file: relFile,
          message: `spec-meta watches missing file(s): ${computed.missing.join(', ')}`,
        })
        continue
      }
      if (meta.snapshotHash !== computed.hash) {
        issues.push({
          code: 'STALE_SPEC',
          file: relFile,
          message: `spec-meta is out of date (recorded ${meta.snapshotHash || '(empty)'}, current ${computed.hash}) for watches: ${computed.files.join(', ')}`,
          fix: 'Run the write-business-spec skill to update generated sections and snapshot-hash.',
        })
      }
    }

    const headContent = verifyFreezeUnchanged ? readFileAtGitHead(relFile) : null
    const headFreezes = new Map()
    if (headContent !== null) {
      const headParsed = parseSpecMarkdown(headContent, relFile)
      for (const f of headParsed.freezes) {
        headFreezes.set(f.id, f)
      }
    }

    for (const freeze of parsed.freezes) {
      checkedFreezes += 1
      if (!freeze.id) {
        issues.push({
          code: 'INVALID_FREEZE',
          file: relFile,
          line: freeze.line,
          message: 'human-freeze block is missing id="..."',
        })
      } else if (seenFreezeIds.has(freeze.id)) {
        issues.push({
          code: 'DUPLICATE_FREEZE_ID',
          file: relFile,
          line: freeze.line,
          message: `Duplicate human-freeze id "${freeze.id}" (already defined in ${seenFreezeIds.get(freeze.id)})`,
        })
      } else {
        seenFreezeIds.set(freeze.id, relFile)
      }

      if (freeze.watches.length === 0) {
        issues.push({
          code: 'INVALID_FREEZE',
          file: relFile,
          line: freeze.line,
          message: `human-freeze "${freeze.id}" must declare watches="..." so drift can be detected`,
        })
      } else {
        const computed = computeWatchesHash(freeze.watches, rootDir)
        if (!computed.ok) {
          issues.push({
            code: 'MISSING_WATCHED_FILE',
            file: relFile,
            line: freeze.line,
            message: `human-freeze "${freeze.id}" watches missing file(s): ${computed.missing.join(', ')}`,
          })
        } else if (freeze.verifiedHash !== computed.hash) {
          issues.push({
            code: 'STALE_FREEZE',
            file: relFile,
            line: freeze.line,
            freezeId: freeze.id,
            message: `human-freeze "${freeze.id}" needs human review (verified-hash ${freeze.verifiedHash || '(empty)'}, current ${computed.hash}) because watched file(s) changed: ${computed.files.join(', ')}`,
            fix: `Review the frozen block in ${relFile} and run: mise run spec:confirm-freeze -- ${freeze.id}`,
          })
        }
      }

      if (verifyFreezeUnchanged && headContent !== null && freeze.id) {
        const prev = headFreezes.get(freeze.id)
        if (prev && prev.body !== freeze.body) {
          issues.push({
            code: 'FREEZE_MUTATED',
            file: relFile,
            line: freeze.line,
            freezeId: freeze.id,
            message: `human-freeze "${freeze.id}" body was modified compared to HEAD. Automated spec updates must preserve frozen block bodies byte-for-byte.`,
          })
        }
      }
    }

    if (verifyFreezeUnchanged && headContent !== null) {
      const currentIds = new Set(parsed.freezes.map((f) => f.id))
      for (const [oldId, oldFreeze] of headFreezes.entries()) {
        if (!currentIds.has(oldId)) {
          issues.push({
            code: 'FREEZE_DELETED',
            file: relFile,
            line: oldFreeze.line,
            freezeId: oldId,
            message: `human-freeze "${oldId}" existed at HEAD and was deleted.`,
          })
        }
      }
    }
  }

  return {
    ok: issues.length === 0,
    filesChecked: mdFiles.length,
    checkedMetas,
    checkedFreezes,
    issues,
  }
}

function cmdCheck(args) {
  let specDir = 'docs/spec'
  let verifyFreezeUnchanged = false
  for (let i = 0; i < args.length; i++) {
    if (args[i] === '--dir' && args[i + 1]) {
      specDir = args[++i]
    } else if (args[i] === '--verify-freeze-unchanged') {
      verifyFreezeUnchanged = true
    }
  }

  const result = runCheck({ specDir, verifyFreezeUnchanged })
  if (result.ok) {
    console.log(
      `spec-check: OK (${result.filesChecked} files, ${result.checkedMetas} spec-meta, ${result.checkedFreezes} human-freeze blocks verified)`,
    )
    process.exit(0)
  }

  console.error(`spec-check: FAILED with ${result.issues.length} issue(s):`)
  for (const issue of result.issues) {
    const loc = issue.line ? `${issue.file}:${issue.line}` : issue.file
    console.error(`- [${issue.code}] ${loc}: ${issue.message}`)
    if (issue.fix) {
      console.error(`  fix: ${issue.fix}`)
    }
  }
  process.exit(1)
}

function cmdConfirmFreeze(args) {
  let targetId = null
  let specDir = 'docs/spec'
  for (let i = 0; i < args.length; i++) {
    if (args[i] === '--dir' && args[i + 1]) {
      specDir = args[++i]
    } else if (!args[i].startsWith('-')) {
      targetId = args[i]
    }
  }

  if (!targetId) {
    console.error(
      'Usage: mise run spec:confirm-freeze -- <freeze-id> [--dir docs/spec]',
    )
    process.exit(2)
  }

  const absSpecDir = path.resolve(ROOT, specDir)
  const mdFiles = listFilesRecursive(absSpecDir, (f) => f.endsWith('.md'))
  let updatedFile = null

  for (const absFile of mdFiles) {
    const relFile = toPosix(path.relative(ROOT, absFile))
    const rawContent = fs.readFileSync(absFile, 'utf8')
    const parsed = parseSpecMarkdown(rawContent, relFile)
    const match = parsed.freezes.find((f) => f.id === targetId)
    if (!match) continue

    const computed = computeWatchesHash(match.watches)
    if (!computed.ok) {
      console.error(
        `Cannot confirm "${targetId}": missing watched file(s): ${computed.missing.join(', ')}`,
      )
      process.exit(1)
    }

    const updatedStartTag = match.startTagRaw.includes('verified-hash=')
      ? match.startTagRaw.replace(
          /verified-hash\s*=\s*"[^"]*"/,
          `verified-hash="${computed.hash}"`,
        )
      : match.startTagRaw.replace(
          /\s*-->$/,
          ` verified-hash="${computed.hash}" -->`,
        )

    const normalized = rawContent.replace(/\r\n/g, '\n')
    const nextContent =
      normalized.slice(0, match.startTagStart) +
      updatedStartTag +
      normalized.slice(match.startTagEnd)

    fs.writeFileSync(absFile, nextContent, 'utf8')
    updatedFile = relFile
    console.log(
      `Confirmed human-freeze "${targetId}" in ${relFile} -> verified-hash="${computed.hash}"`,
    )
    break
  }

  if (!updatedFile) {
    console.error(`human-freeze id "${targetId}" not found under ${specDir}`)
    process.exit(1)
  }
}

const isCli =
  process.argv[1] &&
  path.resolve(process.argv[1]) === path.resolve(new URL(import.meta.url).pathname)

if (isCli) {
  const [command, ...rest] = process.argv.slice(2)
  switch (command) {
    case 'extract':
      cmdExtract()
      break
    case 'hash':
      cmdHash(rest)
      break
    case 'check':
      cmdCheck(rest)
      break
    case 'confirm-freeze':
      cmdConfirmFreeze(rest)
      break
    default:
      console.error(
        'Usage: node scripts/spec-tool.mjs <extract|hash|check|confirm-freeze> [args]',
      )
      process.exit(2)
  }
}
