import type { MessageInitShape } from '@bufbuild/protobuf'
import { get, message, post, put, send } from './request'
import {
  ListPricesResponseSchema,
  MenuItemSchema,
  MenuSchema,
  MenuSectionSchema,
  MenuSetupSchema,
  ModifierGroupSchema,
  PriceListSchema,
  SetPriceRequestSchema,
  TaxRateSchema,
  UpsertItemRequestSchema,
  UpsertMenuRequestSchema,
  UpsertModifierGroupRequestSchema,
  UpsertPriceListRequestSchema,
  UpsertSectionRequestSchema,
  UpsertTaxRateRequestSchema,
} from '@/api/gen/reservario/ordering/v1/menu_service_pb.js'

export const menus = {
  /** The menu as it is priced right now, or one chosen menu. */
  get: (id: string, options: { menuId?: string; includeUnavailable?: boolean } = {}) =>
    get(MenuSchema, `/restaurants/${id}/menu`, { ...options }),
  setup: (id: string) => get(MenuSetupSchema, `/restaurants/${id}/menu/setup`),

  saveMenu: (id: string, body: MessageInitShape<typeof UpsertMenuRequestSchema>) =>
    put(MenuSchema, `/restaurants/${id}/menu`, message(UpsertMenuRequestSchema, body)),
  saveSection: (id: string, menuId: string, body: MessageInitShape<typeof UpsertSectionRequestSchema>) =>
    put(MenuSectionSchema, `/restaurants/${id}/menu/${menuId}/sections`, message(UpsertSectionRequestSchema, body)),
  retireSection: (id: string, sectionId: string) => send('delete', `/restaurants/${id}/menu/sections/${sectionId}`),

  saveItem: (id: string, body: MessageInitShape<typeof UpsertItemRequestSchema>) =>
    put(MenuItemSchema, `/restaurants/${id}/menu/items`, message(UpsertItemRequestSchema, body)),
  setAvailable: (id: string, itemId: string, available: boolean) =>
    post(MenuItemSchema, `/restaurants/${id}/menu/items/${itemId}/availability`, undefined, { params: { available } }),
  retireItem: (id: string, itemId: string) => send('delete', `/restaurants/${id}/menu/items/${itemId}`),

  savePriceList: (id: string, body: MessageInitShape<typeof UpsertPriceListRequestSchema>) =>
    put(PriceListSchema, `/restaurants/${id}/menu/price-lists`, message(UpsertPriceListRequestSchema, body)),
  prices: (id: string, priceListId: string) =>
    get(ListPricesResponseSchema, `/restaurants/${id}/menu/price-lists/${priceListId}/prices`),
  setPrice: (id: string, body: MessageInitShape<typeof SetPriceRequestSchema>) =>
    send('post', `/restaurants/${id}/menu/prices`, message(SetPriceRequestSchema, body)),
  saveTaxRate: (id: string, body: MessageInitShape<typeof UpsertTaxRateRequestSchema>) =>
    put(TaxRateSchema, `/restaurants/${id}/menu/tax-rates`, message(UpsertTaxRateRequestSchema, body)),
  saveModifierGroup: (id: string, body: MessageInitShape<typeof UpsertModifierGroupRequestSchema>) =>
    put(ModifierGroupSchema, `/restaurants/${id}/menu/modifier-groups`, message(UpsertModifierGroupRequestSchema, body)),
  retireModifierGroup: (id: string, groupId: string) =>
    send('delete', `/restaurants/${id}/menu/modifier-groups/${groupId}`),
}
