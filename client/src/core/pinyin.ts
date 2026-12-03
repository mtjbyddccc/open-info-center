import { pinyin } from 'pinyin-pro'

/**
 * 姓名模糊匹配（前端本地）：汉字 / 登录名 / 拼音首字母 / 全拼。
 *
 * <p><b>为什么在前端算</b>：人员候选是「一次拉全量 + 本地过滤」，后端不需要存拼音列、
 * 也不需要拼音检索接口 —— 少一次往返、输入零延迟，也不必给后端加依赖。
 *
 * <p>`surname: 'head'` 让多音字姓氏按姓氏读音取（曾→zeng、单→shan、解→xie、仇→qiu…），
 * 否则「曾磊」用 {@code zl} 搜不到。
 */

interface PyPair {
  /** 首字母串：「梁信钰」→ lxy */
  ini: string
  /** 全拼串：「梁信钰」→ liangxinyu */
  full: string
}

/** 姓名拼音缓存：列表重渲染时不必反复计算（1500 人 × 每次输入都算会卡） */
const cache = new Map<string, PyPair>()

/** 取姓名的拼音首字母与全拼（小写；非汉字原样保留） */
export function pyOf(name: string | null | undefined): PyPair {
  const text = (name || '').trim()
  if (!text) return { ini: '', full: '' }
  const hit = cache.get(text)
  if (hit) return hit

  let ini = ''
  let full = ''
  try {
    ini = pinyin(text, { pattern: 'first', toneType: 'none', type: 'array', surname: 'head' })
      .join('')
      .toLowerCase()
    full = pinyin(text, { toneType: 'none', type: 'array', surname: 'head' }).join('').toLowerCase()
  } catch {
    // 纯英文 / 生僻字符：拼音为空，靠原文匹配兜底
  }
  const pair = { ini, full }
  cache.set(text, pair)
  return pair
}

/**
 * 关键词是否命中：{@code 梁} / {@code lxy} / {@code liang} / {@code liangxinyu} 都能命中「梁信钰」。
 *
 * @param text  姓名（参与拼音匹配）
 * @param kw    输入的关键词
 * @param extra 额外参与「原文包含」的字段，如登录名
 */
export function pyMatch(text: string | null | undefined, kw: string, extra?: string | null): boolean {
  const k = kw.trim().toLowerCase()
  if (!k) return true
  const plain = `${text || ''} ${extra || ''}`.toLowerCase()
  if (plain.includes(k)) return true
  const { ini, full } = pyOf(text)
  return ini.includes(k) || full.includes(k)
}
