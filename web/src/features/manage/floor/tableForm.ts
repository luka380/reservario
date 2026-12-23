import type { MessageInitShape } from '@bufbuild/protobuf'
import type { Table, UpsertTableRequestSchema } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'

export const SHAPES = ['RECTANGLE', 'SQUARE', 'ROUND', 'BOOTH', 'BAR']
export const GRID = 10
export const SMALLEST = 40
const EDGE = 5000

export interface Box {
  posX: number
  posY: number
  width: number
  height: number
}

const onGrid = (value: number, least: number) => Math.min(EDGE, Math.max(least, Math.round(value / GRID) * GRID))

export const snapped = (box: Box): Box => ({
  posX: onGrid(box.posX, 0),
  posY: onGrid(box.posY, 0),
  width: onGrid(box.width, SMALLEST),
  height: onGrid(box.height, SMALLEST),
})

/** A table is saved whole, so moving it has to repeat everything else about it. */
export const requestOf = (table: Table, changes: Partial<Table> = {}): MessageInitShape<typeof UpsertTableRequestSchema> => {
  const next = { ...table, ...changes }
  return {
    id: next.id,
    areaId: next.areaId,
    label: next.label,
    seatsMin: next.seatsMin,
    seatsMax: next.seatsMax,
    shape: next.shape,
    posX: next.posX,
    posY: next.posY,
    width: next.width,
    height: next.height,
    rotation: next.rotation,
    combinable: next.combinable,
    divisible: next.divisible,
  }
}

const NEW: Box = { posX: 0, posY: 0, width: 90, height: 70 }
const ROW = 900
const GAP = 20

const overlap = (a: Box, b: Box) =>
  a.posX < b.posX + b.width + GAP &&
  b.posX < a.posX + a.width + GAP &&
  a.posY < b.posY + b.height + GAP &&
  b.posY < a.posY + a.height + GAP

/** The first empty place for another table, reading the room like a page. */
export function freePlace(tables: Box[]): Box {
  for (let posY = GAP; posY < EDGE; posY += GAP) {
    for (let posX = GAP; posX + NEW.width <= ROW; posX += GAP) {
      const box = { ...NEW, posX, posY }
      if (!tables.some((table) => overlap(box, table))) return box
    }
  }
  return NEW
}

/** `S4` after `S3`, so that a row of tables does not have to be named one by one. */
export function nextLabel(labels: string[]): string {
  const last = labels.at(-1)
  const parts = last && /^(.*?)(\d+)$/.exec(last)
  if (!parts) return labels.length === 0 ? 'S1' : ''
  let number = Number(parts[2]) + 1
  while (labels.includes(`${parts[1]}${number}`)) number += 1
  return `${parts[1]}${number}`
}
