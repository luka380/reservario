import type { MessageInitShape } from '@bufbuild/protobuf'
import { http } from './client'
import { get, message, post, put, send } from './request'
import {
  AddPhotoRequestSchema,
  AreaSchema,
  CombinationSchema,
  CreateRestaurantRequestSchema,
  DefineCombinationRequestSchema,
  FloorPlanSchema,
  ListPhotosResponseSchema,
  ListRestaurantsResponseSchema,
  PhotoSchema,
  RestaurantSchema,
  SetTableStatusRequestSchema,
  SplitTableRequestSchema,
  TableSchema,
  UpdateRestaurantRequestSchema,
  UpsertAreaRequestSchema,
  UpsertTableRequestSchema,
} from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'

export const restaurants = {
  search: (query: string) => get(ListRestaurantsResponseSchema, '/restaurants', { query: query || undefined, size: 60 }),
  mine: () => get(ListRestaurantsResponseSchema, '/restaurants/mine'),
  get: (idOrSlug: string) => get(RestaurantSchema, `/restaurants/${idOrSlug}`),
  create: (body: MessageInitShape<typeof CreateRestaurantRequestSchema>) =>
    post(RestaurantSchema, '/restaurants', message(CreateRestaurantRequestSchema, body)),
  update: (id: string, body: MessageInitShape<typeof UpdateRestaurantRequestSchema>) =>
    put(RestaurantSchema, `/restaurants/${id}`, message(UpdateRestaurantRequestSchema, body)),

  photos: (id: string) => get(ListPhotosResponseSchema, `/restaurants/${id}/photos`),
  photo: async (id: string, photoId: string): Promise<Blob> =>
    (await http.get<Blob>(`/restaurants/${id}/photos/${photoId}`, { responseType: 'blob' })).data,
  addPhoto: (id: string, caption: string, content: Uint8Array) =>
    post(PhotoSchema, `/restaurants/${id}/photos`, message(AddPhotoRequestSchema, { caption, content })),
  removePhoto: (id: string, photoId: string) => send('delete', `/restaurants/${id}/photos/${photoId}`),
}

export const floorPlans = {
  get: async (id: string) => {
    const plan = await get(FloorPlanSchema, `/restaurants/${id}/floor-plan`)
    // S2 comes before S10.
    return { ...plan, tables: [...plan.tables].sort((a, b) => a.label.localeCompare(b.label, 'sr-Latn', { numeric: true })) }
  },
  saveArea: (id: string, body: MessageInitShape<typeof UpsertAreaRequestSchema>) =>
    put(AreaSchema, `/restaurants/${id}/areas`, message(UpsertAreaRequestSchema, body)),
  retireArea: (id: string, areaId: string) => send('delete', `/restaurants/${id}/areas/${areaId}`),
  saveTable: (id: string, body: MessageInitShape<typeof UpsertTableRequestSchema>) =>
    put(TableSchema, `/restaurants/${id}/tables`, message(UpsertTableRequestSchema, body)),
  setTableStatus: (id: string, tableId: string, status: 'ACTIVE' | 'OUT_OF_SERVICE', reason = '') =>
    post(TableSchema, `/restaurants/${id}/tables/${tableId}/status`, message(SetTableStatusRequestSchema, { status, reason })),
  retireTable: (id: string, tableId: string) => send('delete', `/restaurants/${id}/tables/${tableId}`),
  split: (id: string, tableId: string, units: { label: string; seats: number }[]) =>
    post(TableSchema, `/restaurants/${id}/tables/${tableId}/split`, message(SplitTableRequestSchema, { units })),
  unsplit: (id: string, tableId: string) => post(TableSchema, `/restaurants/${id}/tables/${tableId}/unsplit`),
  saveCombination: (id: string, body: MessageInitShape<typeof DefineCombinationRequestSchema>) =>
    put(CombinationSchema, `/restaurants/${id}/combinations`, message(DefineCombinationRequestSchema, body)),
  retireCombination: (id: string, combinationId: string) =>
    send('delete', `/restaurants/${id}/combinations/${combinationId}`),
}
