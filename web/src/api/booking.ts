import type { MessageInitShape } from '@bufbuild/protobuf'
import { toBusinessDate, type IsoDate } from '@/lib/dates'
import { at, get, message, post, put, send, uuids } from './request'
import {
  AssignTablesRequestSchema,
  AvailabilityResponseSchema,
  BlockTableRequestSchema,
  CancelReservationRequestSchema,
  CreateReservationRequestSchema,
  DayGridSchema,
  GuestSchema,
  HoldSlotRequestSchema,
  ListGuestsResponseSchema,
  ListReservationsResponseSchema,
  LookupReservationRequestSchema,
  ModifyReservationRequestSchema,
  ReleaseHoldRequestSchema,
  ReservationSchema,
  SeatWalkInRequestSchema,
  SlotHoldSchema,
  UpsertGuestRequestSchema,
} from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'

export interface AvailabilityQuery {
  date: IsoDate
  partySize: number
  areaId?: string
  forStaff?: boolean
}

export interface Hold {
  token: string
  unitIds: string[]
  seatingAt: Date
  expiresAt: number
}

type NewBooking = Omit<MessageInitShape<typeof CreateReservationRequestSchema>, 'date' | '$typeName'> & { date: IsoDate }

export const booking = {
  availability: (restaurantId: string, query: AvailabilityQuery) =>
    get(AvailabilityResponseSchema, `/restaurants/${restaurantId}/availability`, { ...query }),

  hold: async (restaurantId: string, unitIds: string[], seatingAt: Date): Promise<Hold> => {
    const slot = await post(
      SlotHoldSchema,
      `/restaurants/${restaurantId}/holds`,
      message(HoldSlotRequestSchema, { tableUnitIds: uuids(unitIds), seatingAt: at(seatingAt) }),
    )
    return { token: slot.holdToken, unitIds, seatingAt, expiresAt: Date.now() + slot.expiresInSeconds * 1000 }
  },
  releaseHold: (restaurantId: string, hold: Hold) =>
    send(
      'delete',
      `/restaurants/${restaurantId}/holds`,
      message(ReleaseHoldRequestSchema, {
        holdToken: hold.token,
        tableUnitIds: uuids(hold.unitIds),
        seatingAt: at(hold.seatingAt),
      }),
    ),

  create: (restaurantId: string, { date, ...body }: NewBooking, key: string) =>
    post(
      ReservationSchema,
      `/restaurants/${restaurantId}/reservations`,
      message(CreateReservationRequestSchema, { ...body, date: toBusinessDate(date) }),
      { key },
    ),
  walkIn: (restaurantId: string, party: { unitIds: string[]; partySize: number; name: string }, key: string) =>
    post(
      ReservationSchema,
      `/restaurants/${restaurantId}/walk-ins`,
      message(SeatWalkInRequestSchema, {
        tableUnitIds: uuids(party.unitIds),
        partySize: party.partySize,
        name: party.name,
      }),
      { key },
    ),

  on: (restaurantId: string, date: IsoDate) =>
    get(ListReservationsResponseSchema, `/restaurants/${restaurantId}/reservations`, { date }),
  mine: () => get(ListReservationsResponseSchema, '/me/reservations'),
  get: (idOrCode: string) => get(ReservationSchema, `/reservations/${idOrCode}`),
  /** For somebody without an account: the code and something else about the booking. */
  lookup: (code: string, contact: string) =>
    post(ReservationSchema, '/reservations/lookup', message(LookupReservationRequestSchema, { code, contact })),

  change: (id: string, body: MessageInitShape<typeof ModifyReservationRequestSchema>) =>
    put(ReservationSchema, `/reservations/${id}`, message(ModifyReservationRequestSchema, body)),
  cancel: (id: string, proof: { reason?: string; contact?: string } = {}) =>
    post(ReservationSchema, `/reservations/${id}/cancel`, message(CancelReservationRequestSchema, proof)),
  seat: (id: string) => post(ReservationSchema, `/reservations/${id}/seat`),
  complete: (id: string) => post(ReservationSchema, `/reservations/${id}/complete`),
  noShow: (id: string) => post(ReservationSchema, `/reservations/${id}/no-show`),
  reinstate: (id: string) => post(ReservationSchema, `/reservations/${id}/reinstate`),
  tableReady: (id: string) => post(ReservationSchema, `/reservations/${id}/table-ready`),
  assignTables: (id: string, unitIds: string[]) =>
    post(ReservationSchema, `/reservations/${id}/tables`, message(AssignTablesRequestSchema, { tableUnitIds: uuids(unitIds) })),

  dayGrid: (restaurantId: string, date: IsoDate) => get(DayGridSchema, `/restaurants/${restaurantId}/day-grid`, { date }),
  block: (restaurantId: string, body: { unitIds: string[]; from: Date; to: Date; reason: string }) =>
    send(
      'post',
      `/restaurants/${restaurantId}/blocks`,
      message(BlockTableRequestSchema, {
        tableUnitIds: uuids(body.unitIds),
        from: at(body.from),
        to: at(body.to),
        reason: body.reason,
      }),
    ),
  releaseBlock: (restaurantId: string, occupancyId: string) =>
    send('delete', `/restaurants/${restaurantId}/blocks/${occupancyId}`),

  guests: (restaurantId: string, query: string) =>
    get(ListGuestsResponseSchema, `/restaurants/${restaurantId}/guests`, { query: query || undefined }),
  saveGuest: (restaurantId: string, body: MessageInitShape<typeof UpsertGuestRequestSchema>) =>
    put(GuestSchema, `/restaurants/${restaurantId}/guests`, message(UpsertGuestRequestSchema, body)),
}
