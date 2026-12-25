export interface VehicleSpec {
  id: string
  name: string
  code: string
  /** 货厢内净尺寸 cm：装箱算法使用 */
  inner: { length: number; width: number; height: number }
  /** 货厢外尺寸 cm：建模使用 */
  outer: { length: number; width: number; height: number }
  cab: { length: number; width: number; height: number; gap: number }
  chassis: {
    frameHeight: number
    groundClearance: number
    frontOverhang: number
    rearOverhang: number
  }
  /** 轴位置 z 相对车头最前端（保险杠），单位 cm */
  axles: { z: number; radius: number; width: number; dual: boolean }[]
  maxPayloadKg: number
}

// 示例内净尺寸需按实车铭牌/实测核定后替换。
const cab96 = { length: 230, width: 245, height: 290, gap: 12 }
const chassis96 = {
  frameHeight: 28, groundClearance: 45, frontOverhang: 140, rearOverhang: 60,
}
const axles96 = [
  { z: 140, radius: 52, width: 30, dual: false },
  { z: 820, radius: 52, width: 30, dual: true },
  { z: 960, radius: 52, width: 30, dual: true },
]

export const VEHICLES: VehicleSpec[] = [
  {
    id: 'V96-01',
    name: '9.6m 厢式货车',
    code: 'V96-01',
    inner: { length: 960, width: 240, height: 250 },
    outer: { length: 980, width: 250, height: 265 },
    cab: cab96,
    chassis: chassis96,
    axles: axles96,
    maxPayloadKg: 16000,
  },
  {
    id: 'V68-01',
    name: '6.8m 厢式货车',
    code: 'V68-01',
    inner: { length: 680, width: 240, height: 250 },
    outer: { length: 700, width: 250, height: 265 },
    cab: { length: 210, width: 240, height: 280, gap: 12 },
    chassis: { ...chassis96, frontOverhang: 120, rearOverhang: 50 },
    axles: [
      { z: 120, radius: 48, width: 28, dual: false },
      { z: 680, radius: 48, width: 28, dual: true },
    ],
    maxPayloadKg: 10000,
  },
  {
    id: 'V42-01',
    name: '4.2m 厢式货车',
    code: 'V42-01',
    inner: { length: 420, width: 210, height: 210 },
    outer: { length: 435, width: 220, height: 225 },
    cab: { length: 180, width: 210, height: 245, gap: 10 },
    chassis: {
      frameHeight: 22, groundClearance: 38, frontOverhang: 100, rearOverhang: 40,
    },
    axles: [
      { z: 100, radius: 40, width: 24, dual: false },
      { z: 440, radius: 40, width: 24, dual: true },
    ],
    maxPayloadKg: 4500,
  },
]

export const DEFAULT_VEHICLE_ID = 'V96-01'

export function findVehicle(id: string): VehicleSpec | undefined {
  return VEHICLES.find((v) => v.id === id)
}
