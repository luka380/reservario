import { http } from './client'
import { decode } from './decode'
import { idempotent } from './idempotency'
import {
  FloorPlanSchema,
  ListRestaurantsResponseSchema,
  RestaurantSchema,
} from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import {
  BusinessDaySchema,
  ListBusinessDaysResponseSchema,
  ListPlansResponseSchema,
  MaterializeResponseSchema,
  PreviewDaysResponseSchema,
  SchedulePlanSchema,
} from '@/api/gen/reservario/restaurant/v1/schedule_service_pb.js'
import {
  AssignmentSchema,
  DayRosterSchema,
  ListStaffResponseSchema,
  ServiceSectionSchema,
  ShiftSchema,
  StaffMemberSchema,
} from '@/api/gen/reservario/restaurant/v1/staff_service_pb.js'
import {
  AvailabilityResponseSchema,
  DayGridSchema,
  ListGuestsResponseSchema,
  ListReservationsResponseSchema,
  ReservationSchema,
  SlotHoldSchema,
} from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'
import {
  MenuItemSchema,
  MenuSchema,
  MenuSectionSchema,
  PriceListSchema,
  TaxRateSchema,
} from '@/api/gen/reservario/ordering/v1/menu_service_pb.js'
import {
  ListOpenSessionsResponseSchema,
  TableSessionSchema,
} from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import {
  BillSchema,
  GetBillsResponseSchema,
  ReceiptSchema,
} from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'
import { TimelinePageSchema } from '@/api/gen/reservario/timeline/v1/timeline_service_pb.js'
import {
  ListNotificationsResponseSchema,
  UnreadCountSchema,
} from '@/api/gen/reservario/notification/v1/notification_service_pb.js'

/**
 * Every call the screens make, in one place, each decoded through its contract schema.
 *
 * Kept flat and boring on purpose: a screen asks for a thing and gets a typed thing back.
 * The interesting decisions — which permission, which idempotency key — belong at the call
 * site where a person can see them next to the button that triggers them.
 */

const get = async <S extends Parameters<typeof decode>[0]>(
  schema: S,
  url: string,
  params?: Record<string, unknown>,
) => decode(schema, (await http.get(url, { params })).data)

const post = async <S extends Parameters<typeof decode>[0]>(
  schema: S,
  url: string,
  body?: unknown,
  key?: string,
) => decode(schema, (await http.post(url, body ?? {}, key ? idempotent(key) : undefined)).data)

const put = async <S extends Parameters<typeof decode>[0]>(schema: S, url: string, body: unknown) =>
  decode(schema, (await http.put(url, body)).data)

// ---- restaurants and the floor plan -----------------------------------------

export const restaurants = {
  list: (query?: string, city?: string) =>
    get(ListRestaurantsResponseSchema, '/restaurants', { query, city, size: 40 }),
  get: (idOrSlug: string) => get(RestaurantSchema, `/restaurants/${idOrSlug}`),
  floorPlan: (restaurantId: string, includeRetired = false) =>
    get(FloorPlanSchema, `/restaurants/${restaurantId}/floor-plan`, { includeRetired }),
  upsertArea: (restaurantId: string, body: unknown) =>
    put(RestaurantSchema, `/restaurants/${restaurantId}/areas`, body),
  upsertTable: (restaurantId: string, body: unknown) =>
    http.put(`/restaurants/${restaurantId}/tables`, body).then((r) => r.data),
  setTableStatus: (restaurantId: string, tableId: string, status: string, reason?: string) =>
    http
      .post(`/restaurants/${restaurantId}/tables/${tableId}/status`, { status, reason })
      .then((r) => r.data),
  splitTable: (restaurantId: string, tableId: string, units: { label: string; seats: number }[]) =>
    http
      .post(`/restaurants/${restaurantId}/tables/${tableId}/split`, { units })
      .then((r) => r.data),
  unsplitTable: (restaurantId: string, tableId: string) =>
    http.post(`/restaurants/${restaurantId}/tables/${tableId}/unsplit`).then((r) => r.data),
  retireTable: (restaurantId: string, tableId: string) =>
    http.delete(`/restaurants/${restaurantId}/tables/${tableId}`),
  defineCombination: (restaurantId: string, body: unknown) =>
    http.put(`/restaurants/${restaurantId}/combinations`, body).then((r) => r.data),
}

// ---- availability and reservations ------------------------------------------

export interface AvailabilityQuery {
  restaurantId: string
  date: string
  partySize: number
  preferredAt?: string
  windowMinutes?: number
  areaId?: string
}

export const booking = {
  availability: (q: AvailabilityQuery) =>
    get(AvailabilityResponseSchema, `/restaurants/${q.restaurantId}/availability`, {
      date: q.date,
      partySize: q.partySize,
      preferredAt: q.preferredAt,
      windowMinutes: q.windowMinutes ?? 120,
      areaId: q.areaId,
    }),

  dayGrid: (restaurantId: string, date: string) =>
    get(DayGridSchema, `/restaurants/${restaurantId}/day-grid`, { date }),

  hold: (restaurantId: string, tableUnitIds: string[], seatingAt: string) =>
    post(SlotHoldSchema, `/restaurants/${restaurantId}/holds`, {
      tableUnitIds: tableUnitIds.map((value) => ({ value })),
      seatingAt,
    }),

  releaseHold: (restaurantId: string, holdToken: string, tableUnitIds: string[]) =>
    http.delete(`/restaurants/${restaurantId}/holds`, {
      data: { holdToken, tableUnitIds: tableUnitIds.map((value) => ({ value })) },
    }),

  create: (restaurantId: string, body: unknown, idempotencyKey: string) =>
    post(ReservationSchema, `/restaurants/${restaurantId}/reservations`, body, idempotencyKey),

  list: (restaurantId: string, params: { date?: string; status?: string }) =>
    get(ListReservationsResponseSchema, `/restaurants/${restaurantId}/reservations`, params),

  mine: () => get(ListReservationsResponseSchema, '/me/reservations'),

  get: (idOrCode: string) => get(ReservationSchema, `/reservations/${idOrCode}`),

  cancel: (id: string, reason?: string) => post(ReservationSchema, `/reservations/${id}/cancel`, { reason }),
  seat: (id: string) => post(ReservationSchema, `/reservations/${id}/seat`),
  complete: (id: string) => post(ReservationSchema, `/reservations/${id}/complete`),
  noShow: (id: string) => post(ReservationSchema, `/reservations/${id}/no-show`),
  assignTables: (id: string, tableUnitIds: string[]) =>
    post(ReservationSchema, `/reservations/${id}/tables`, {
      tableUnitIds: tableUnitIds.map((value) => ({ value })),
    }),

  block: (restaurantId: string, tableUnitIds: string[], from: string, to: string, reason: string) =>
    http.post(`/restaurants/${restaurantId}/blocks`, {
      tableUnitIds: tableUnitIds.map((value) => ({ value })),
      from,
      to,
      reason,
    }),
  releaseBlock: (restaurantId: string, occupancyId: string) =>
    http.delete(`/restaurants/${restaurantId}/blocks/${occupancyId}`),

  guests: (restaurantId: string, query?: string) =>
    get(ListGuestsResponseSchema, `/restaurants/${restaurantId}/guests`, { query }),
}

// ---- schedules ---------------------------------------------------------------

export const schedules = {
  plans: (restaurantId: string) =>
    get(ListPlansResponseSchema, `/restaurants/${restaurantId}/schedule/plans`),
  upsertPlan: (restaurantId: string, body: unknown) =>
    put(SchedulePlanSchema, `/restaurants/${restaurantId}/schedule/plans`, body),
  upsertRule: (restaurantId: string, planId: string, body: unknown) =>
    http
      .put(`/restaurants/${restaurantId}/schedule/plans/${planId}/rules`, body)
      .then((r) => r.data),
  deleteRule: (restaurantId: string, ruleId: string) =>
    http.delete(`/restaurants/${restaurantId}/schedule/rules/${ruleId}`),
  setTurnTimes: (restaurantId: string, bands: unknown[]) =>
    http.put(`/restaurants/${restaurantId}/schedule/turn-times`, { bands }),

  day: (restaurantId: string, date: string) =>
    get(BusinessDaySchema, `/restaurants/${restaurantId}/days/${date}`),
  days: (restaurantId: string, from: string, to: string) =>
    get(ListBusinessDaysResponseSchema, `/restaurants/${restaurantId}/days`, { from, to }),
  preview: (restaurantId: string, days = 60) =>
    get(PreviewDaysResponseSchema, `/restaurants/${restaurantId}/schedule/preview`, { days }),
  materialize: (restaurantId: string, days = 60) =>
    post(MaterializeResponseSchema, `/restaurants/${restaurantId}/schedule/materialize?days=${days}`),
  override: (restaurantId: string, date: string, body: unknown) =>
    post(BusinessDaySchema, `/restaurants/${restaurantId}/days/${date}/override`, body),
  editToday: (restaurantId: string, body: unknown) =>
    post(BusinessDaySchema, `/restaurants/${restaurantId}/days/today`, body),
}

// ---- staff --------------------------------------------------------------------

export const staff = {
  list: (restaurantId: string, includeInactive = false) =>
    get(ListStaffResponseSchema, `/restaurants/${restaurantId}/staff`, { includeInactive }),
  upsert: (restaurantId: string, body: unknown) =>
    put(StaffMemberSchema, `/restaurants/${restaurantId}/staff`, body),
  deactivate: (restaurantId: string, staffId: string) =>
    http.delete(`/restaurants/${restaurantId}/staff/${staffId}`),
  upsertSection: (restaurantId: string, body: unknown) =>
    put(ServiceSectionSchema, `/restaurants/${restaurantId}/sections`, body),
  planShift: (restaurantId: string, body: unknown) =>
    post(ShiftSchema, `/restaurants/${restaurantId}/shifts`, body),
  publishShifts: (restaurantId: string, date: string) =>
    http.post(`/restaurants/${restaurantId}/shifts/publish?date=${date}`),
  cancelShift: (restaurantId: string, shiftId: string) =>
    http.delete(`/restaurants/${restaurantId}/shifts/${shiftId}`),
  assign: (restaurantId: string, body: unknown) =>
    post(AssignmentSchema, `/restaurants/${restaurantId}/assignments`, body),
  roster: (restaurantId: string, date: string) =>
    get(DayRosterSchema, `/restaurants/${restaurantId}/roster`, { date }),
}

// ---- menu ---------------------------------------------------------------------

export const menu = {
  get: (restaurantId: string, includeUnavailable = false) =>
    get(MenuSchema, `/restaurants/${restaurantId}/menu`, { includeUnavailable }),
  upsertMenu: (restaurantId: string, body: unknown) =>
    put(MenuSchema, `/restaurants/${restaurantId}/menu`, body),
  upsertSection: (restaurantId: string, menuId: string, body: unknown) =>
    put(MenuSectionSchema, `/restaurants/${restaurantId}/menu/${menuId}/sections`, body),
  upsertItem: (restaurantId: string, body: unknown) =>
    put(MenuItemSchema, `/restaurants/${restaurantId}/menu/items`, body),
  setAvailability: (restaurantId: string, itemId: string, available: boolean) =>
    post(MenuItemSchema, `/restaurants/${restaurantId}/menu/items/${itemId}/availability?available=${available}`),
  retireItem: (restaurantId: string, itemId: string) =>
    http.delete(`/restaurants/${restaurantId}/menu/items/${itemId}`),
  upsertPriceList: (restaurantId: string, body: unknown) =>
    put(PriceListSchema, `/restaurants/${restaurantId}/menu/price-lists`, body),
  setPrice: (restaurantId: string, body: unknown) =>
    http.post(`/restaurants/${restaurantId}/menu/prices`, body),
  upsertTaxRate: (restaurantId: string, body: unknown) =>
    put(TaxRateSchema, `/restaurants/${restaurantId}/menu/tax-rates`, body),
}

// ---- table sessions and bills ---------------------------------------------------

export const pos = {
  openSessions: (restaurantId: string) =>
    get(ListOpenSessionsResponseSchema, `/restaurants/${restaurantId}/sessions`),
  session: (restaurantId: string, sessionId: string) =>
    get(TableSessionSchema, `/restaurants/${restaurantId}/sessions/${sessionId}`),
  open: (restaurantId: string, body: unknown, idempotencyKey: string) =>
    post(TableSessionSchema, `/restaurants/${restaurantId}/sessions`, body, idempotencyKey),
  move: (restaurantId: string, sessionId: string, body: unknown) =>
    post(TableSessionSchema, `/restaurants/${restaurantId}/sessions/${sessionId}/move`, body),
  close: (restaurantId: string, sessionId: string) =>
    post(TableSessionSchema, `/restaurants/${restaurantId}/sessions/${sessionId}/close`),

  addLines: (restaurantId: string, sessionId: string, lines: unknown[], idempotencyKey: string) =>
    post(
      TableSessionSchema,
      `/restaurants/${restaurantId}/sessions/${sessionId}/lines`,
      { lines },
      idempotencyKey,
    ),
  updateLine: (restaurantId: string, sessionId: string, lineId: string, body: unknown) =>
    put(TableSessionSchema, `/restaurants/${restaurantId}/sessions/${sessionId}/lines/${lineId}`, body),
  // A void carries its reason in the body of a DELETE, because the reason is the point:
  // it is what a manager reads in the timeline afterwards.
  voidLine: async (restaurantId: string, sessionId: string, lineId: string, reason: string) => {
    const { data } = await http.delete(
      `/restaurants/${restaurantId}/sessions/${sessionId}/lines/${lineId}`,
      { data: { reason } },
    )
    return decode(TableSessionSchema, data)
  },
  fireCourse: (restaurantId: string, sessionId: string, courseNo: number) =>
    post(TableSessionSchema, `/restaurants/${restaurantId}/sessions/${sessionId}/courses/${courseNo}/fire`),
  serveLine: (restaurantId: string, sessionId: string, lineId: string) =>
    post(TableSessionSchema, `/restaurants/${restaurantId}/sessions/${sessionId}/lines/${lineId}/serve`),

  bills: (restaurantId: string, sessionId: string) =>
    get(GetBillsResponseSchema, `/restaurants/${restaurantId}/sessions/${sessionId}/bills`),
  split: (restaurantId: string, sessionId: string, body: unknown) =>
    post(GetBillsResponseSchema, `/restaurants/${restaurantId}/sessions/${sessionId}/bills/split`, body),
  discount: (restaurantId: string, sessionId: string, billId: string, body: unknown) =>
    post(BillSchema, `/restaurants/${restaurantId}/sessions/${sessionId}/bills/${billId}/discount`, body),
  pay: (restaurantId: string, billId: string, body: unknown, idempotencyKey: string) =>
    post(BillSchema, `/restaurants/${restaurantId}/bills/${billId}/payments`, body, idempotencyKey),
  issueReceipt: (restaurantId: string, billId: string, idempotencyKey: string) =>
    post(ReceiptSchema, `/restaurants/${restaurantId}/bills/${billId}/receipt`, {}, idempotencyKey),
  receipt: (restaurantId: string, billId: string) =>
    get(ReceiptSchema, `/restaurants/${restaurantId}/bills/${billId}/receipt`),
  reprint: (restaurantId: string, billId: string) =>
    post(ReceiptSchema, `/restaurants/${restaurantId}/bills/${billId}/receipt/reprint`),
}

// ---- history and notifications ---------------------------------------------------

export const timeline = {
  restaurant: (restaurantId: string, params: { from?: string; to?: string; cursor?: string }) =>
    get(TimelinePageSchema, `/restaurants/${restaurantId}/timeline`, { size: 50, ...params }),
  stream: (restaurantId: string, streamType: string, streamId: string) =>
    get(TimelinePageSchema, `/restaurants/${restaurantId}/timeline/${streamType}/${streamId}`),
  search: (restaurantId: string, params: Record<string, unknown>) =>
    get(TimelinePageSchema, `/restaurants/${restaurantId}/timeline/search`, { size: 50, ...params }),
}

export const notifications = {
  list: (unreadOnly = false) =>
    get(ListNotificationsResponseSchema, '/notifications', { unreadOnly }),
  unreadCount: () => get(UnreadCountSchema, '/notifications/unread-count'),
  markRead: (id: string) => http.post(`/notifications/${id}/read`),
  markAllRead: (restaurantId?: string) =>
    http.post('/notifications/read-all', {}, { params: { restaurantId } }),
}
