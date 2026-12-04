import { isDeepStrictEqual } from 'node:util'
import { readFile, writeFile } from 'node:fs/promises'
import { join } from 'node:path'

export const name = 'magpie-mobile-sync'
export const inject = ['settings', 'profileContext']

const baseURL = 'http://127.0.0.1:3425/v1'
const header = 'Bearer magpie-dsh-go'
const sectionName = 'llm-pi-ai'
const legacyId = 'magpie-mobile'
const userAgent = 'DSH-Go/Magpie-Mobile'
const intervalMs = 15_000
const thinkingLevels = new Set(['off', 'minimal', 'low', 'medium', 'high', 'xhigh', 'max'])

function modelEntry(row) {
  const model = { id: row.id }
  if (typeof row.display_name === 'string' && row.display_name) model.name = row.display_name
  if (Number.isSafeInteger(row.context_window) && row.context_window > 0) model.contextWindow = row.context_window
  if (Number.isSafeInteger(row.max_output_tokens) && row.max_output_tokens > 0) model.maxTokens = row.max_output_tokens
  const modalities = Array.isArray(row.modalities) ? row.modalities : row.modalities?.input
  if (Array.isArray(modalities)) {
    const input = ['text', 'image'].filter(value => modalities.includes(value))
    if (input.length) model.input = input
  }
  const levels = row.reasoning_levels ?? row.supported_reasoning_levels?.map(item => item.effort)
  if (Array.isArray(levels)) {
    const efforts = {}
    for (const effort of levels) {
      const level = effort === 'none' ? 'off' : effort
      if (thinkingLevels.has(level)) efforts[level] = effort
    }
    if (Object.keys(efforts).length) model.reasoningEfforts = efforts
  }
  return model
}

async function readModels(signal) {
  const response = await fetch(baseURL + '/models', {
    headers: { Authorization: header }, signal, redirect: 'error',
  })
  if (!response.ok) throw new Error('Magpie HTTP ' + response.status)
  const catalog = await response.json()
  if (!Array.isArray(catalog.data)) throw new Error('Magpie 模型目录缺少 data 数组')
  const groups = new Map()
  for (const row of catalog.data) {
    if (typeof row?.id !== 'string' || !row.id) throw new Error('Magpie 模型目录含有无效 ID')
    const prefix = row.id.includes('/') ? row.id.split('/')[0] : ''
    const owner = row.owned_by === 'group' || prefix === 'group' ? 'group'
      : row.owned_by && row.owned_by !== 'magpie' ? row.owned_by : prefix || 'magpie'
    const labelPrefix = (row.display_name ?? row.id) + ' · '
    const title = row.magpie_label?.startsWith(labelPrefix) ? row.magpie_label.slice(labelPrefix.length) : ''
    const group = groups.get(owner) ?? { owner, title: '', items: new Map() }
    if (title && !group.title) group.title = title
    group.items.set(row.id, modelEntry(row))
    groups.set(owner, group)
  }
  return [...groups.values()].map(({ owner, title, items }) => ({
    owner, title: owner === 'group' ? '路由组' : title || owner[0].toUpperCase() + owner.slice(1),
    models: [...items.values()].sort((a, b) => a.id.localeCompare(b.id)),
  })).sort((a, b) => a.owner.localeCompare(b.owner))
}

function managed(id, route) {
  if (route?.baseURL !== baseURL || route.headers?.Authorization !== header) return false
  if (id === legacyId && route.displayName === 'Magpie') return true
  return (id === legacyId || id.startsWith(legacyId + '-')) && route.headers?.['User-Agent'] === userAgent
}

async function legacyOwner(ctx, routes, groups) {
  const file = join(ctx.profileContext.dir, 'magpie-mobile-sync-owner.txt')
  try { return (await readFile(file, 'utf8')).trim() }
  catch (error) { if (error.code !== 'ENOENT') throw error }
  const old = routes[legacyId]
  if (!managed(legacyId, old)) return undefined
  const first = old.models?.[0]?.id
  if (!first) return undefined
  const owner = groups.find(group => group.models.some(model => model.id === first))?.owner
    ?? (first.includes('/') ? first.split('/')[0] : 'magpie')
  await writeFile(file, owner, 'utf8')
  return owner
}

async function publish(ctx, groups) {
  const section = ctx.settings.describe({ redactSecrets: true }).find(row => row.ns === sectionName)
  if (!section) throw new Error('DSH 的 llm-pi-ai 渠道尚未就绪')
  const current = section.value?.providers ?? {}
  const legacy = await legacyOwner(ctx, current, groups)
  const keep = new Set()
  const ops = []
  for (const { owner, title, models } of groups) {
    const id = owner === legacy ? legacyId : legacyId + '-' + encodeURIComponent(owner)
    if (current[id] && !managed(id, current[id])) {
      ctx.logger.warn('Magpie 渠道名已被其他配置占用：' + id)
      continue
    }
    keep.add(id)
    const route = {
      displayName: title + ' · Magpie', api: 'openai-completions', baseURL,
      headers: { Authorization: header, 'User-Agent': userAgent }, models,
    }
    if (!isDeepStrictEqual(section.user?.providers?.[id], route)) {
      ops.push({ op: 'set', path: ['providers', id], value: route })
    }
  }
  for (const [id, route] of Object.entries(current)) {
    if (managed(id, route) && !keep.has(id)) ops.push({ op: 'unset', path: ['providers', id] })
  }
  if (ops.length) await ctx.settings.mutate(sectionName, ops, section.revision)
}

export function apply(ctx) {
  const stop = new AbortController()
  let timer
  let lastModels
  let lastError
  async function refresh() {
    try {
      const signal = AbortSignal.any([stop.signal, AbortSignal.timeout(6000)])
      const models = await readModels(signal)
      if (stop.signal.aborted) return
      if (!isDeepStrictEqual(models, lastModels)) {
        await publish(ctx, models)
        lastModels = models
      }
      lastError = undefined
    } catch (error) {
      const message = error.cause?.code ?? error.message
      if (!stop.signal.aborted && message !== lastError) ctx.logger.warn('Magpie 模型同步：' + message)
      lastError = message
    } finally {
      if (!stop.signal.aborted) timer = setTimeout(refresh, intervalMs)
    }
  }
  ctx.effect(() => {
    void refresh()
    return () => { stop.abort(); clearTimeout(timer) }
  })
}
