/**
 * 二维码编码（byte 模式、纠错等级 M、版本 1~10 自适应）——OMP PDA
 * 设备管理页绑定令牌二维码呈现（backend §128：明文仅回一次供生成
 * 二维码）。零第三方依赖自写（离线环境无 qrcode 包可装）；令牌为
 * 43 字符 base64url，落 V4-M。页面同时呈现明文兜底手输。
 * 算法口径：ISO/IEC 18004——GF(256) 原始多项式 0x11D、Reed-Solomon
 * 纠错、分块交织、8 掩码罚分评估（N1=3/N2=3/N3=40/N4=10）。
 */

/** EC-M 分块表：[每块纠错码字数, [[块数, 每块数据码字], ...]]，版本 1~10 */
const EC_M_BLOCKS: [number, [number, number][]][] = [
  [10, [[1, 16]]],
  [16, [[1, 28]]],
  [26, [[1, 44]]],
  [18, [[2, 32]]],
  [24, [[2, 43]]],
  [16, [[4, 27]]],
  [18, [[4, 31]]],
  [22, [[2, 38], [2, 39]]],
  [22, [[3, 36], [2, 37]]],
  [26, [[4, 43], [1, 44]]],
]

const ALIGNMENT_CENTERS: number[][] = [
  [],
  [6, 18],
  [6, 22],
  [6, 26],
  [6, 30],
  [6, 34],
  [6, 22, 38],
  [6, 24, 42],
  [6, 26, 46],
  [6, 28, 50],
]

const REMAINDER_BITS = [0, 7, 7, 7, 7, 7, 0, 0, 0, 0]

// GF(256) 指数/对数表（原始元 2，多项式 0x11D）
const GF_EXP = new Array<number>(512)
const GF_LOG = new Array<number>(256)
{
  let x = 1
  for (let i = 0; i < 255; i++) {
    GF_EXP[i] = x
    GF_LOG[x] = i
    x <<= 1
    if (x & 0x100) x ^= 0x11d
  }
  for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255]
}

function gfMul(a: number, b: number): number {
  return a === 0 || b === 0 ? 0 : GF_EXP[GF_LOG[a] + GF_LOG[b]]
}

/** Reed-Solomon 纠错码字（生成多项式 ∏(x - α^i)） */
function rsErrorCorrection(data: number[], ecLength: number): number[] {
  const generator = [1]
  for (let i = 0; i < ecLength; i++) {
    const next = new Array<number>(generator.length + 1).fill(0)
    for (let j = 0; j < generator.length; j++) {
      next[j] ^= gfMul(generator[j], GF_EXP[i])
      next[j + 1] ^= generator[j]
    }
    generator.splice(0, generator.length, ...next)
  }
  const remainder = new Array<number>(ecLength).fill(0)
  for (const byte of data) {
    const factor = byte ^ remainder.shift()!
    remainder.push(0)
    for (let i = 0; i < ecLength; i++) {
      remainder[i] ^= gfMul(generator[ecLength - 1 - i], factor)
    }
  }
  return remainder
}

function dataCapacityCodewords(version: number): number {
  return EC_M_BLOCKS[version - 1][1].reduce((sum, [count, size]) => sum + count * size, 0)
}

function byteCapacity(version: number): number {
  const countBits = version <= 9 ? 8 : 16
  return Math.floor((dataCapacityCodewords(version) * 8 - 4 - countBits) / 8)
}

/** 数据码字组装：模式 0100 + 长度 + 数据 + 终止符 + 填充 EC/11 交替 */
function buildDataCodewords(bytes: Uint8Array, version: number): number[] {
  const capacity = dataCapacityCodewords(version)
  const bits: number[] = []
  const push = (value: number, length: number) => {
    for (let i = length - 1; i >= 0; i--) bits.push((value >> i) & 1)
  }
  push(0b0100, 4)
  push(bytes.length, version <= 9 ? 8 : 16)
  for (const byte of bytes) push(byte, 8)
  push(0, Math.min(4, capacity * 8 - bits.length))
  while (bits.length % 8 !== 0) bits.push(0)
  const codewords: number[] = []
  for (let i = 0; i < bits.length; i += 8) {
    codewords.push(bits.slice(i, i + 8).reduce((acc, bit) => (acc << 1) | bit, 0))
  }
  for (let pad = 0xec; codewords.length < capacity; pad ^= 0xec ^ 0x11) {
    codewords.push(pad)
  }
  return codewords
}

/** 分块、逐块纠错、数据与纠错分别交织 */
function interleaveWithEc(data: number[], version: number): number[] {
  const [ecLength, groups] = EC_M_BLOCKS[version - 1]
  const blocks: { data: number[]; ec: number[] }[] = []
  let offset = 0
  for (const [count, size] of groups) {
    for (let i = 0; i < count; i++) {
      const block = data.slice(offset, offset + size)
      offset += size
      blocks.push({ data: block, ec: rsErrorCorrection(block, ecLength) })
    }
  }
  const result: number[] = []
  const maxData = Math.max(...blocks.map((b) => b.data.length))
  for (let i = 0; i < maxData; i++) {
    for (const block of blocks) if (i < block.data.length) result.push(block.data[i])
  }
  for (let i = 0; i < ecLength; i++) {
    for (const block of blocks) result.push(block.ec[i])
  }
  return result
}

/** 格式信息 15 位（EC-M 指示 00 + 掩码 3 位，BCH 生成 0x537，掩码 0x5412） */
export function qrFormatBits(mask: number): number {
  const data = mask // EC-M = 0b00 << 3 | mask
  let remainder = data
  for (let i = 0; i < 10; i++) {
    remainder = (remainder << 1) ^ ((remainder >> 9) * 0x537)
  }
  return ((data << 10) | (remainder & 0x3ff)) ^ 0x5412
}

/** 版本信息 18 位（V>=7，BCH 生成 0x1F25） */
function qrVersionBits(version: number): number {
  let remainder = version
  for (let i = 0; i < 12; i++) {
    remainder = (remainder << 1) ^ ((remainder >> 11) * 0x1f25)
  }
  return (version << 12) | (remainder & 0xfff)
}

type Matrix = (boolean | null)[][]

function drawFunctionPatterns(matrix: Matrix, version: number): void {
  const size = matrix.length
  const set = (x: number, y: number, dark: boolean) => {
    if (x >= 0 && x < size && y >= 0 && y < size) matrix[y][x] = dark
  }
  // 时序图案
  for (let i = 0; i < size; i++) {
    set(i, 6, i % 2 === 0)
    set(6, i, i % 2 === 0)
  }
  // 定位图案 + 分隔符
  const finder = (cx: number, cy: number) => {
    for (let dy = -4; dy <= 4; dy++) {
      for (let dx = -4; dx <= 4; dx++) {
        const dist = Math.max(Math.abs(dx), Math.abs(dy))
        set(cx + dx, cy + dy, dist !== 2 && dist !== 4)
      }
    }
  }
  finder(3, 3)
  finder(size - 4, 3)
  finder(3, size - 4)
  // 对齐图案（与定位重叠的三处跳过）
  const centers = ALIGNMENT_CENTERS[version - 1]
  for (const cy of centers) {
    for (const cx of centers) {
      const overlapsFinder =
        (cx === centers[0] && cy === centers[0]) ||
        (cx === centers[centers.length - 1] && cy === centers[0]) ||
        (cx === centers[0] && cy === centers[centers.length - 1])
      if (overlapsFinder) continue
      for (let dy = -2; dy <= 2; dy++) {
        for (let dx = -2; dx <= 2; dx++) {
          set(cx + dx, cy + dy, Math.max(Math.abs(dx), Math.abs(dy)) !== 1)
        }
      }
    }
  }
  // 格式信息预留（先占位，掩码选定后回填）+ 暗模块
  for (let i = 0; i < 9; i++) {
    if (matrix[8][i] === null) matrix[8][i] = false
    if (matrix[i][8] === null) matrix[i][8] = false
  }
  for (let i = 0; i < 8; i++) {
    matrix[8][size - 1 - i] = false
    matrix[size - 1 - i][8] = false
  }
  matrix[size - 8][8] = true
  // 版本信息（V>=7）
  if (version >= 7) {
    const bits = qrVersionBits(version)
    for (let i = 0; i < 18; i++) {
      const dark = ((bits >> i) & 1) === 1
      matrix[Math.floor(i / 3)][size - 11 + (i % 3)] = dark
      matrix[size - 11 + (i % 3)][Math.floor(i / 3)] = dark
    }
  }
}

function drawFormatBits(matrix: Matrix, mask: number): void {
  const size = matrix.length
  const bits = qrFormatBits(mask)
  const bit = (i: number) => ((bits >> i) & 1) === 1
  for (let i = 0; i <= 5; i++) matrix[8][i] = bit(i)
  matrix[8][7] = bit(6)
  matrix[8][8] = bit(7)
  matrix[7][8] = bit(8)
  for (let i = 9; i < 15; i++) matrix[14 - i][8] = bit(i)
  for (let i = 0; i < 8; i++) matrix[size - 1 - i][8] = bit(i)
  for (let i = 8; i < 15; i++) matrix[8][size - 15 + i] = bit(i)
  matrix[size - 8][8] = true
}

const MASKS: ((x: number, y: number) => boolean)[] = [
  (x, y) => (x + y) % 2 === 0,
  (_x, y) => y % 2 === 0,
  (x) => x % 3 === 0,
  (x, y) => (x + y) % 3 === 0,
  (x, y) => (Math.floor(y / 2) + Math.floor(x / 3)) % 2 === 0,
  (x, y) => ((x * y) % 2) + ((x * y) % 3) === 0,
  (x, y) => (((x * y) % 2) + ((x * y) % 3)) % 2 === 0,
  (x, y) => (((x + y) % 2) + ((x * y) % 3)) % 2 === 0,
]

/** 掩码罚分（规则 1~4） */
function penaltyScore(m: boolean[][]): number {
  const size = m.length
  let score = 0
  const lines: boolean[][] = []
  for (let y = 0; y < size; y++) lines.push(m[y])
  for (let x = 0; x < size; x++) lines.push(m.map((row) => row[x]))
  for (const line of lines) {
    // 规则 1：同色连续 >=5
    let runColor = line[0]
    let runLength = 1
    for (let i = 1; i <= size; i++) {
      if (i < size && line[i] === runColor) {
        runLength++
      } else {
        if (runLength >= 5) score += 3 + (runLength - 5)
        runColor = line[i]
        runLength = 1
      }
    }
    // 规则 3：1011101 前后四连白
    const pattern = [true, false, true, true, true, false, true]
    for (let i = 0; i + 7 <= size; i++) {
      if (!pattern.every((v, j) => line[i + j] === v)) continue
      const before = i >= 4 && line.slice(i - 4, i).every((v) => !v)
      const after = i + 11 <= size && line.slice(i + 7, i + 11).every((v) => !v)
      if (before || after) score += 40
    }
  }
  // 规则 2：2x2 同色块
  for (let y = 0; y < size - 1; y++) {
    for (let x = 0; x < size - 1; x++) {
      if (m[y][x] === m[y][x + 1] && m[y][x] === m[y + 1][x] && m[y][x] === m[y + 1][x + 1]) {
        score += 3
      }
    }
  }
  // 规则 4：黑模块占比偏离 50%
  const dark = m.flat().filter(Boolean).length
  const percent = (dark * 100) / (size * size)
  score += Math.floor(Math.abs(percent - 50) / 5) * 10
  return score
}

/**
 * 文本 → 二维码模块矩阵（true=黑，不含静区；呈现时外加 4 模块白边）。
 * byte 模式 UTF-8、EC-M、版本 1~10 自适应；超 V10-M 容量（213 字节）明示拒绝。
 */
export function encodeQrMatrix(text: string): boolean[][] {
  const bytes = new TextEncoder().encode(text)
  let version = 0
  for (let v = 1; v <= 10; v++) {
    if (bytes.length <= byteCapacity(v)) {
      version = v
      break
    }
  }
  if (version === 0) throw new Error('超出二维码容量（V10-M 上限 213 字节）')
  const size = version * 4 + 17
  const codewords = interleaveWithEc(buildDataCodewords(bytes, version), version)
  const dataBits: number[] = []
  for (const cw of codewords) {
    for (let i = 7; i >= 0; i--) dataBits.push((cw >> i) & 1)
  }
  for (let i = 0; i < REMAINDER_BITS[version - 1]; i++) dataBits.push(0)

  let best: boolean[][] | null = null
  let bestScore = Infinity
  for (let mask = 0; mask < 8; mask++) {
    const matrix: Matrix = Array.from({ length: size }, () => new Array<boolean | null>(size).fill(null))
    drawFunctionPatterns(matrix, version)
    // 数据位 zigzag 自右下、跳过时序列 6
    let bitIndex = 0
    for (let right = size - 1; right >= 1; right -= 2) {
      if (right === 6) right = 5
      for (let vert = 0; vert < size; vert++) {
        for (const x of [right, right - 1]) {
          const y = ((right + 1) & 2) === 0 ? size - 1 - vert : vert
          if (matrix[y][x] !== null) continue
          let dark = bitIndex < dataBits.length && dataBits[bitIndex++] === 1
          if (MASKS[mask](x, y)) dark = !dark
          matrix[y][x] = dark
        }
      }
    }
    drawFormatBits(matrix, mask)
    const filled = matrix.map((row) => row.map((cell) => cell === true))
    const score = penaltyScore(filled)
    if (score < bestScore) {
      bestScore = score
      best = filled
    }
  }
  return best!
}
