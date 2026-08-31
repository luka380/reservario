import { useMemo, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { booking, pos, restaurants } from '@/api/endpoints'
import { useActionKey } from '@/api/idempotency'
import { useCan } from '@/auth/permissions'
import { useEventStream } from '@/lib/useEventStream'
import { formatTime, instantOf, isoToday, people } from '@/lib/format'
import { useNow } from '@/lib/useNow'
import { Button, ErrorNotice, Spinner } from '@/components/ui'
import type { Table } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import type { UnitOccupancy } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'
import type { Reservation } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'

type UnitState = 'FREE' | 'HELD' | 'RESERVED_SOON' | 'SEATED' | 'NEEDS_BILL' | 'BLOCKED'

const SOON_MINUTES = 45

export default function Floor() {
  const { slug = '' } = useParams()
  const { t } = useTranslation()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const [selected, setSelected] = useState<string[]>([])

  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  const restaurantId = restaurant.data?.id?.value
  const timezone = restaurant.data?.timezone ?? 'Europe/Belgrade'
  const canSeat = useCan('reservation:seat', restaurantId)
  const canBlock = useCan('table:manage', restaurantId)
  const canOrder = useCan('order:create', restaurantId)

  const streamState = useEventStream(restaurantId)
  // Table state depends on the clock as much as on the data, so the clock has to be an input.
  const now = useNow()

  const plan = useQuery({
    queryKey: ['floor-plan', restaurantId],
    enabled: Boolean(restaurantId),
    queryFn: () => restaurants.floorPlan(restaurantId!),
  })

  const grid = useQuery({
    queryKey: ['day-grid', restaurantId],
    enabled: Boolean(restaurantId),
    queryFn: () => booking.dayGrid(restaurantId!, isoToday()),
    refetchInterval: 60_000,
  })

  const reservations = useQuery({
    queryKey: ['reservations', restaurantId],
    enabled: Boolean(restaurantId),
    queryFn: () => booking.list(restaurantId!, { date: isoToday() }),
  })

  const sessions = useQuery({
    queryKey: ['sessions', restaurantId],
    enabled: Boolean(restaurantId) && canOrder,
    queryFn: () => pos.openSessions(restaurantId!),
  })

  /**
   * Which unit is in what state right now — the one thing the whole screen is about.
   *
   * Three sources, because no one of them is enough. The day grid says when each unit is
   * spoken for. The reservation list says who has actually sat down: parties arrive early
   * and linger late, so a table whose booking starts in an hour can already have people at
   * it. And an open bill means someone is there whatever the other two say — a walk-in has
   * no booking at all, and a table drawn green with a bill running on it is a table a host
   * will try to give away.
   */
  const stateByUnit = useMemo(() => {
    const seatedUnits = new Set(
      (reservations.data?.reservations ?? [])
        .filter((reservation) => reservation.status === 'SEATED')
        .flatMap((reservation) => reservation.tableUnitIds.map((unit) => unit.value)),
    )
    const billing = new Set(
      (sessions.data?.sessions ?? [])
        .filter((session) => session.status === 'OPEN')
        .flatMap((session) => session.tableUnitIds.map((unit) => unit.value)),
    )

    const states = new Map<string, { state: UnitState; until?: Date; reservationId?: string }>()
    for (const unit of grid.data?.units ?? []) {
      const unitId = unit.tableUnitId!.value
      const byClock = occupancyState(unit, now)
      const occupied = seatedUnits.has(unitId) || billing.has(unitId)
      states.set(
        unitId,
        occupied && byClock.state !== 'BLOCKED' ? { ...byClock, state: 'SEATED' } : byClock,
      )
    }
    return states
  }, [grid.data, reservations.data, sessions.data, now])

  const sessionByUnit = useMemo(() => {
    const map = new Map<string, string>()
    for (const session of sessions.data?.sessions ?? []) {
      for (const unit of session.tableUnitIds) map.set(unit.value, session.id!.value)
    }
    return map
  }, [sessions.data])

  const seat = useMutation({
    mutationFn: (reservationId: string) => booking.seat(reservationId),
    onSuccess: () => void queryClient.invalidateQueries({ queryKey: ['day-grid', restaurantId] }),
  })

  /**
   * The reservation already sitting at a selected table, if there is one.
   *
   * Opening a bill on a seated party is not a walk-in, and treating it as one loses the
   * link between the table and the booking — the guest count, the name, and the thread the
   * timeline follows from the reservation through to the receipt.
   */
  const seatedHere = useMemo(() => {
    if (selected.length === 0) return null
    return (
      (reservations.data?.reservations ?? []).find(
        (reservation) =>
          reservation.status === 'SEATED' &&
          reservation.tableUnitIds.some((unit) => selected.includes(unit.value)),
      ) ?? null
    )
  }, [reservations.data, selected])

  const openKey = useActionKey()
  const openSession = useMutation({
    mutationFn: (units: { ids: string[]; labels: string[] }) =>
      pos.open(
        restaurantId!,
        {
          ...(seatedHere ? { reservationId: { value: seatedHere.id!.value } } : {}),
          tableUnitIds: units.ids.map((value) => ({ value })),
          tableLabels: units.labels,
          guestCount: seatedHere?.partySize ?? 2,
        },
        openKey.current(),
      ),
    onSuccess: (session) => {
      openKey.done()
      setSelected([])
      void navigate(`/sala/${slug}/sto/${session.id!.value}`)
    },
  })

  const merge = useMutation({
    mutationFn: ({ reservationId, units }: { reservationId: string; units: string[] }) =>
      booking.assignTables(reservationId, units),
    onSuccess: () => {
      setSelected([])
      void queryClient.invalidateQueries({ queryKey: ['day-grid', restaurantId] })
    },
  })

  if (restaurant.isPending || plan.isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />
  if (plan.error) return <ErrorNotice error={plan.error} />

  const upcoming = (reservations.data?.reservations ?? [])
    .filter((r) => r.status === 'CONFIRMED')
    .sort(byArrival)

  return (
    <div style={{ display: 'grid', gridTemplateRows: 'auto auto 1fr', height: 'calc(100vh - 60px)' }}>
      <ArrivalsRail
        reservations={upcoming}
        timezone={timezone}
        now={now}
        onSeat={(id) => seat.mutate(id)}
        canSeat={canSeat}
      />

      <div
        style={{
          display: 'flex',
          alignItems: 'center',
          gap: 'var(--sp-3)',
          padding: 'var(--sp-2) var(--sp-4)',
          borderBottom: '1px solid var(--c-border)',
        }}
      >
        <StreamIndicator state={streamState} />
        <span style={{ color: 'var(--c-text-dim)' }}>{t('floor.selected', { count: selected.length })}</span>
        <div style={{ marginLeft: 'auto', display: 'flex', gap: 'var(--sp-2)' }}>
          <Button
            variant={seatedHere ? 'primary' : 'ghost'}
            disabled={selected.length === 0}
            disabledReason={selected.length === 0 ? t('floor.selected', { count: 0 }) : undefined}
            onClick={() =>
              openSession.mutate({
                ids: selected,
                labels: selected.map((id) => labelOf(plan.data?.tables ?? [], id)),
              })
            }
          >
            {seatedHere ? t('floor.openSession') : t('floor.walkIn')}
          </Button>
          <Link to={`/sala/${slug}/rezervacije`}>
            <Button>{t('nav.guest')}</Button>
          </Link>
        </div>
      </div>

      {(seat.error != null || openSession.error != null || merge.error != null) && (
        <div style={{ padding: 'var(--sp-3)' }}>
          <ErrorNotice error={seat.error ?? openSession.error ?? merge.error} />
        </div>
      )}

      <FloorCanvas
        tables={plan.data.tables}
        stateByUnit={stateByUnit}
        sessionByUnit={sessionByUnit}
        selected={selected}
        timezone={timezone}
        onToggle={(unitId) =>
          setSelected((current) =>
            current.includes(unitId) ? current.filter((id) => id !== unitId) : [...current, unitId],
          )
        }
        onOpenSession={(sessionId) => void navigate(`/sala/${slug}/sto/${sessionId}`)}
        canBlock={canBlock}
      />
    </div>
  )
}

function occupancyState(unit: UnitOccupancy, now: number): { state: UnitState; until?: Date; reservationId?: string } {
  for (const busy of unit.busy) {
    const from = instantOf(busy.from)?.getTime() ?? 0
    const to = instantOf(busy.to)?.getTime() ?? 0
    const reservationId = busy.reservationId?.value

    if (now >= from && now < to) {
      if (busy.kind === 'BLOCK' || busy.kind === 'MAINTENANCE') return { state: 'BLOCKED' }
      return { state: 'SEATED', until: new Date(to), reservationId }
    }
    // A table whose party arrives within the hour is not free to give away.
    if (from > now && from - now < SOON_MINUTES * 60_000) {
      return { state: 'RESERVED_SOON', until: new Date(from), reservationId }
    }
  }
  return { state: 'FREE' }
}

function labelOf(tables: Table[], unitId: string): string {
  for (const table of tables) {
    for (const unit of table.units) {
      if (unit.id?.value === unitId) {
        return unit.label && unit.label !== 'whole' ? `${table.label}${unit.label}` : table.label
      }
    }
  }
  return '?'
}

function byArrival(a: Reservation, b: Reservation) {
  return (Number(a.seatingAt?.seconds ?? 0) - Number(b.seatingAt?.seconds ?? 0))
}

/**
 * The floor, drawn from the plan's own geometry.
 *
 * Positions come from the manager's editor rather than from a layout algorithm, because a
 * host recognises their room by its shape. Every table shows its label and its state in
 * words as well as colour — a colour-blind host on a dim terrace still has to be able to
 * read the floor.
 */
function FloorCanvas({
  tables,
  stateByUnit,
  sessionByUnit,
  selected,
  timezone,
  onToggle,
  onOpenSession,
  canBlock,
}: {
  tables: Table[]
  stateByUnit: Map<string, { state: UnitState; until?: Date }>
  sessionByUnit: Map<string, string>
  selected: string[]
  timezone: string
  onToggle: (unitId: string) => void
  onOpenSession: (sessionId: string) => void
  canBlock: boolean
}) {
  const { t } = useTranslation()
  const bounds = tables.reduce(
    (box, table) => ({
      w: Math.max(box.w, table.posX + table.width + 40),
      h: Math.max(box.h, table.posY + table.height + 40),
    }),
    { w: 800, h: 600 },
  )

  return (
    <div style={{ overflow: 'auto', padding: 'var(--sp-4)', background: 'var(--c-surface)' }}>
      <div style={{ position: 'relative', width: bounds.w, height: bounds.h }}>
        {tables
          .filter((table) => table.status === 'ACTIVE')
          .map((table) => {
            const units = table.units.filter((u) => u.status === 'ACTIVE')
            return (
              <div
                key={table.id?.value}
                style={{
                  position: 'absolute',
                  left: table.posX,
                  top: table.posY,
                  width: table.width,
                  height: table.height,
                  transform: `rotate(${table.rotation}deg)`,
                  display: 'grid',
                  gridTemplateColumns: `repeat(${units.length}, 1fr)`,
                  gap: 2,
                }}
              >
                {units.map((unit) => {
                  const unitId = unit.id!.value
                  const info = stateByUnit.get(unitId) ?? { state: 'FREE' as UnitState }
                  const sessionId = sessionByUnit.get(unitId)
                  const isSelected = selected.includes(unitId)
                  const label =
                    unit.label && unit.label !== 'whole' ? `${table.label}${unit.label}` : table.label

                  return (
                    <button
                      key={unitId}
                      type="button"
                      onClick={() => (sessionId ? onOpenSession(sessionId) : onToggle(unitId))}
                      aria-pressed={isSelected}
                      // The accessible name carries the state, which is right for a screen
                      // reader and wrong to select by: it changes as the evening moves on.
                      data-unit={label}
                      data-state={info.state}
                      aria-label={`${label} — ${t(`floor.state.${info.state}`)}`}
                      style={{
                        background: STATE_STYLE[info.state].fill,
                        color: STATE_STYLE[info.state].ink,
                        border: isSelected
                          ? '3px solid var(--c-accent)'
                          : '1px solid var(--c-border-strong)',
                        borderRadius: table.shape === 'ROUND' ? '50%' : 'var(--radius)',
                        boxShadow: isSelected ? 'var(--shadow)' : 'var(--shadow-sm)',
                        transition: 'background var(--slow) var(--ease), border-color var(--fast) var(--ease)',
                        cursor: 'pointer',
                        display: 'flex',
                        flexDirection: 'column',
                        alignItems: 'center',
                        justifyContent: 'center',
                        gap: 2,
                        padding: 2,
                      }}
                    >
                      <strong>{label}</strong>
                      <span style={{ fontSize: 'var(--fs-sm)', opacity: 0.75 }}>{unit.seats}</span>
                      {info.until && (
                        <span style={{ fontSize: 'var(--fs-sm)' }}>{formatTime(info.until, timezone)}</span>
                      )}
                    </button>
                  )
                })}
              </div>
            )
          })}
      </div>
      <Legend canBlock={canBlock} />
    </div>
  )
}

/**
 * Each state's fill and the ink that goes on it.
 *
 * Paired on purpose: a fill without a matching text colour is how a light-on-light label
 * happens the first time someone adds a state. Both are asserted against WCAG AA.
 */
const STATE_STYLE: Record<UnitState, { fill: string; ink: string }> = {
  FREE: { fill: 'var(--c-free)', ink: 'var(--c-free-ink)' },
  HELD: { fill: 'var(--c-held)', ink: 'var(--c-held-ink)' },
  RESERVED_SOON: { fill: 'var(--c-soon)', ink: 'var(--c-soon-ink)' },
  SEATED: { fill: 'var(--c-seated)', ink: 'var(--c-seated-ink)' },
  NEEDS_BILL: { fill: 'var(--c-bill)', ink: 'var(--c-bill-ink)' },
  BLOCKED: { fill: 'var(--c-blocked)', ink: 'var(--c-blocked-ink)' },
}

function Legend({ canBlock }: { canBlock: boolean }) {
  const { t } = useTranslation()
  const states: UnitState[] = canBlock
    ? ['FREE', 'RESERVED_SOON', 'SEATED', 'NEEDS_BILL', 'BLOCKED']
    : ['FREE', 'RESERVED_SOON', 'SEATED', 'NEEDS_BILL']

  return (
    <ul style={{ display: 'flex', gap: 'var(--sp-3)', listStyle: 'none', padding: 'var(--sp-3) 0 0', margin: 0, flexWrap: 'wrap' }}>
      {states.map((state) => (
        <li key={state} style={{ display: 'flex', alignItems: 'center', gap: 'var(--sp-1)', fontSize: 'var(--fs-sm)' }}>
          <span
            style={{
              width: 14,
              height: 14,
              borderRadius: 4,
              background: STATE_STYLE[state].fill,
              border: '1px solid var(--c-border-strong)',
            }}
          />
          {t(`floor.state.${state}`)}
        </li>
      ))}
    </ul>
  )
}

/** The next three hours, so the host can see the shape of the evening coming. */
function ArrivalsRail({
  reservations,
  timezone,
  now,
  onSeat,
  canSeat,
}: {
  reservations: Reservation[]
  timezone: string
  now: number
  onSeat: (id: string) => void
  canSeat: boolean
}) {
  const { t } = useTranslation()
  const horizon = now + 3 * 60 * 60 * 1000
  const soon = reservations.filter((r) => (instantOf(r.seatingAt)?.getTime() ?? 0) < horizon)

  return (
    <div style={{ display: 'flex', gap: 'var(--sp-2)', padding: 'var(--sp-3) var(--sp-4)', overflowX: 'auto', borderBottom: '1px solid var(--c-border)' }}>
      <strong style={{ alignSelf: 'center', marginRight: 'var(--sp-2)' }}>{t('floor.arrivals')}</strong>
      {soon.length === 0 && <span style={{ color: 'var(--c-text-dim)' }}>{t('floor.noArrivals')}</span>}
      {soon.map((reservation) => (
        <div
          key={reservation.id?.value}
          style={{
            border: '1px solid var(--c-border)',
            borderRadius: 'var(--radius)',
            padding: 'var(--sp-2)',
            minWidth: 170,
            background: 'var(--c-bg)',
          }}
        >
          <strong>{formatTime(instantOf(reservation.seatingAt), timezone)}</strong>{' '}
          <span style={{ color: 'var(--c-text-dim)' }}>{reservation.tableLabels.join('+')}</span>
          <div>{reservation.contactName}</div>
          <div style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}>{people(reservation.partySize)}</div>
          <Button
            style={{ marginTop: 'var(--sp-2)', width: '100%' }}
            disabled={!canSeat}
            disabledReason={canSeat ? undefined : t('errors.PERMISSION_DENIED')}
            onClick={() => onSeat(reservation.id!.value)}
          >
            {t('floor.seat')}
          </Button>
        </div>
      ))}
    </div>
  )
}

function StreamIndicator({ state }: { state: 'connecting' | 'live' | 'reconnecting' }) {
  const { t } = useTranslation()
  const colour = state === 'live' ? 'var(--c-ok)' : state === 'reconnecting' ? 'var(--c-warn)' : 'var(--c-text-dim)'
  const label = state === 'live' ? t('floor.live') : t('floor.reconnecting')

  return (
    <span aria-live="polite" style={{ display: 'flex', alignItems: 'center', gap: 'var(--sp-1)', color: colour }}>
      <span style={{ width: 9, height: 9, borderRadius: '50%', background: colour }} />
      {label}
    </span>
  )
}
