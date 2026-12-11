// scripts/lib/scene-validator.mjs
// 场景配置的公共校验：JSON Schema 子集校验器 + 表达式符号解析。
// 为什么自己写：引入 ajv 会让每轮测试多一个依赖，而配置里用到的 Schema 关键字只有十几条。
// 约束边界：只实现 draft 2020-12 里本仓库实际用到的关键字，新增关键字要同时补这里的实现与自测。

export const typeOf = (v) => {
  if (v === null) return 'null'
  if (Array.isArray(v)) return 'array'
  if (Number.isInteger(v)) return 'integer'
  return typeof v
}

const typeMatches = (v, t) => {
  const actual = typeOf(v)
  if (t === 'number') return actual === 'number' || actual === 'integer'
  return actual === t
}

export const validateSchema = (schema, data, path, errors, rootSchema) => {
  if (!schema || typeof schema !== 'object') return
  if (schema.$ref) {
    const name = schema.$ref.replace('#/$defs/', '')
    const target = rootSchema['$defs']?.[name]
    if (!target) {
      errors.push(path + ' 引用了不存在的 $defs.' + name)
      return
    }
    return validateSchema(target, data, path, errors, rootSchema)
  }
  if (schema.type) {
    const types = Array.isArray(schema.type) ? schema.type : [schema.type]
    if (!types.some((t) => typeMatches(data, t))) {
      errors.push(path + ' 期望类型 ' + types.join('|') + '，实际 ' + typeOf(data))
      return
    }
  }
  if (schema.enum && !schema.enum.includes(data)) {
    errors.push(path + ' 取值不在枚举内: ' + JSON.stringify(data))
  }
  if (typeof data === 'string') {
    if (schema.minLength !== undefined && data.length < schema.minLength) {
      errors.push(path + ' 长度小于 ' + schema.minLength)
    }
    if (schema.maxLength !== undefined && data.length > schema.maxLength) {
      errors.push(path + ' 长度大于 ' + schema.maxLength)
    }
    if (schema.pattern && !new RegExp(schema.pattern).test(data)) {
      errors.push(path + ' 不匹配 ' + schema.pattern + ': ' + data)
    }
  }
  if (typeof data === 'number') {
    if (schema.minimum !== undefined && data < schema.minimum) errors.push(path + ' 小于 ' + schema.minimum)
    if (schema.maximum !== undefined && data > schema.maximum) errors.push(path + ' 大于 ' + schema.maximum)
  }
  if (schema.oneOf) {
    const hits = schema.oneOf.filter((sub) => {
      const local = []
      validateSchema(sub, data, path, local, rootSchema)
      return local.length === 0
    })
    if (hits.length !== 1) errors.push(path + ' 应恰好命中 oneOf 中的一项，实际 ' + hits.length)
  }
  if (Array.isArray(data)) {
    if (schema.minItems !== undefined && data.length < schema.minItems) {
      errors.push(path + ' 元素少于 ' + schema.minItems)
    }
    if (schema.items) data.forEach((item, i) => validateSchema(schema.items, item, path + '[' + i + ']', errors, rootSchema))
  }
  if (typeOf(data) === 'object') {
    for (const req of schema.required ?? []) {
      if (!(req in data)) errors.push(path + ' 缺少必填字段 ' + req)
    }
    const props = schema.properties ?? {}
    for (const [k, v] of Object.entries(data)) {
      if (props[k]) {
        validateSchema(props[k], v, path + '.' + k, errors, rootSchema)
      } else if (schema.additionalProperties === false) {
        errors.push(path + ' 出现未声明字段 ' + k)
      }
    }
  }
}

// 表达式里允许出现的函数与关键字。表达式不是脚本，函数只能从这里取；
// 出现未登记的标识符说明配置引用了不存在或尚未实现的量，加载期就该拒绝。
export const EXPRESSION_KEYWORDS = new Set([
  'avg', 'sum', 'count', 'min', 'max', 'abs', 'round', 'floor', 'ceil',
  'if', 'then', 'else', 'and', 'or', 'not', 'now', 'true', 'false',
])

export const expressionSymbols = (expression) =>
  [...String(expression).matchAll(/[A-Za-z_][A-Za-z0-9_]*/g)].map((m) => m[0])

export const unresolvedSymbols = (expression, allowed) =>
  [...new Set(expressionSymbols(expression))].filter((s) => !EXPRESSION_KEYWORDS.has(s) && !allowed.has(s))
