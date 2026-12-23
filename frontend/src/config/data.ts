/** 冻结数据日期（与后端 dataset.version / data_dictionary asOfDate 对应的 2026-09-30）。
 *  页面里的“截至/近 30 天/超期/到期”等业务判断都以这个日期为基准，不用运行机器的当前时间。 */
export const DATA_AS_OF = '2026-09-30'

/** 以快照日期为基准的 yyyy-MM-dd 字符串加减天数（按 UTC 计算，避免时区把日期挪一天）。 */
export function shiftDate(isoDate: string, days: number): string {
  const date = new Date(`${isoDate}T00:00:00Z`)
  date.setUTCDate(date.getUTCDate() + days)
  return date.toISOString().slice(0, 10)
}

export function formatAmount(value: number, fractionDigits = 2): string {
  return Number(value).toLocaleString('zh-CN', {
    minimumFractionDigits: fractionDigits,
    maximumFractionDigits: fractionDigits,
  })
}

/** 把金额（元）压成“亿 / 万”可读文字。 */
export function formatMoney(value: number): { value: string; unit: string } {
  if (Math.abs(value) >= 1e8) return { value: (value / 1e8).toFixed(2), unit: '亿元' }
  if (Math.abs(value) >= 1e4) return { value: (value / 1e4).toFixed(1), unit: '万元' }
  return { value: value.toFixed(0), unit: '元' }
}
