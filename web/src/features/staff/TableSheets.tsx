import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { booking } from '@/api/booking'
import { useActionKey } from '@/api/idempotency'
import { pos } from '@/api/pos'
import { floorPlans } from '@/api/restaurants'
import { Button, ErrorNotice, Field, Sheet, Stepper } from '@/components/ui'
import { clockIn, instantAt, msOf, todayIn } from '@/lib/dates'
import { formatTime, people } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { Table } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import type { FloorUnit } from './floorModel'
import { FLOOR } from './stale'

/** How long to look for the bill before going on without it, in milliseconds. */
const PATIENCE = 6000

/** The bill opens a moment after the party is seated. A look that fails only means "not yet". */
async function billOf(restaurantId: string, reservationId: string): Promise<string | undefined> {
  const until = Date.now() + PATIENCE
  while (Date.now() < until) {
    const open = await pos.openSessions(restaurantId).catch(() => null)
    const session = open?.sessions.find((one) => one.reservationId?.value === reservationId)
    if (session) return session.id!.value
    await new Promise((resolve) => setTimeout(resolve, 400))
  }
  return undefined
}

export function WalkInSheet({ units, onClose, onSeated }: { units: FloorUnit[]; onClose: () => void; onSeated: (sessionId?: string) => void }) {
  const { t } = useTranslation()
  const { id, can, timezone } = useHere()
  const seats = units.reduce((sum, unit) => sum + unit.seats, 0)
  const [partySize, setPartySize] = useState(Math.min(2, seats))
  const [name, setName] = useState('')
  const once = useActionKey()
  const nextAt = Math.min(...units.flatMap((unit) => (unit.next ? [msOf(unit.next.seatingAt)] : [])))
  const seat = useAction(
    async () => {
      const seated = await once((key) => booking.walkIn(id, { unitIds: units.map((unit) => unit.id), partySize, name: name.trim() }, key))
      return can('order:create') ? billOf(id, seated.id!.value) : undefined
    },
    { stale: FLOOR, onDone: (sessionId) => { onClose(); onSeated(sessionId) } },
  )

  return (
    <Sheet title={`${t('floor.walkIn')} · ${units.map((unit) => unit.label).join(' + ')}`} onClose={onClose}>
      <form
        className="stack"
        onSubmit={(event) => {
          event.preventDefault()
          seat.mutate()
        }}
      >
        {Number.isFinite(nextAt) && (
          <p className="notice notice--warn">{t('floor.nextParty', { time: formatTime(nextAt, timezone) })}</p>
        )}
        <div className="row row--between">
          <span>{t('booking.partySize')}</span>
          <Stepper label={t('booking.partySize')} value={partySize} onChange={setPartySize} />
        </div>
        {partySize > seats && <p className="warn flush">{t('floor.moreThanSeats', { count: seats })}</p>}
        <Field label={t('floor.guestName')}>
          <input className="input" maxLength={120} value={name} onChange={(e) => setName(e.target.value)} />
        </Field>
        <ErrorNotice error={seat.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={seat.isPending}>
            {t('floor.seatParty', { party: people(partySize) })}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}

/** Takes tables out of use for a while: a wobbly leg, a private party, a leaking roof. */
export function BlockSheet({ units, now, onClose }: { units: FloorUnit[]; now: number; onClose: () => void }) {
  const { t } = useTranslation()
  const { id, timezone } = useHere()
  const [form, setForm] = useState({
    date: todayIn(timezone, now),
    from: clockIn(now, timezone),
    untilDate: todayIn(timezone, now + 2 * 60 * 60_000),
    until: clockIn(now + 2 * 60 * 60_000, timezone),
    reason: '',
  })
  const field = (name: keyof typeof form) => ({
    className: 'input',
    required: true,
    value: form[name],
    onChange: (event: React.ChangeEvent<HTMLInputElement>) => setForm({ ...form, [name]: event.target.value }),
  })
  const block = useAction(
    () =>
      booking.block(id, {
        unitIds: units.map((unit) => unit.id),
        from: instantAt(form.date, form.from, timezone),
        to: instantAt(form.untilDate, form.until, timezone),
        reason: form.reason,
      }),
    { stale: FLOOR, onDone: onClose },
  )
  return (
    <Sheet title={`${t('floor.block')} · ${units.map((unit) => unit.label).join(' + ')}`} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          block.mutate()
        }}
      >
        <div className="pair">
          <Field label={t('app.fromDate')}>
            <input type="date" {...field('date')} />
          </Field>
          <Field label={t('app.fromTime')}>
            <input type="time" {...field('from')} />
          </Field>
        </div>
        <div className="pair">
          <Field label={t('app.toDate')}>
            <input type="date" {...field('untilDate')} />
          </Field>
          <Field label={t('app.toTime')}>
            <input type="time" {...field('until')} />
          </Field>
        </div>
        <Field label={t('floor.blockReason')}>
          <input {...field('reason')} maxLength={500} />
        </Field>
        <ErrorNotice error={block.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={block.isPending}>
            {t('floor.block')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}

/** Makes several smaller tables out of a large one. Between them they keep all its seats. */
export function SplitSheet({ table, onClose }: { table: Table; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [parts, setParts] = useState(() => evenly(table.seatsMax, 2))
  const total = parts.reduce((sum, seats) => sum + seats, 0)
  const divide = useAction(
    () => floorPlans.split(id, table.id!.value, parts.map((seats, index) => ({ label: LETTERS[index]!, seats }))),
    { stale: FLOOR, onDone: onClose },
  )
  return (
    <Sheet title={`${t('floor.divide')} · ${table.label}`} onClose={onClose}>
      <div className="stack">
        <div className="row row--between">
          <span>{t('floor.parts')}</span>
          <Stepper
            label={t('floor.parts')}
            value={parts.length}
            min={2}
            max={Math.min(LETTERS.length, table.seatsMax)}
            onChange={(count) => setParts(evenly(table.seatsMax, count))}
          />
        </div>
        {parts.map((seats, index) => (
          <div key={LETTERS[index]} className="row row--between">
            <strong>
              {table.label}/{LETTERS[index]}
            </strong>
            <Stepper
              label={`${table.label}/${LETTERS[index]}`}
              value={seats}
              max={table.seatsMax}
              onChange={(next) => setParts(parts.map((other, i) => (i === index ? next : other)))}
            />
          </div>
        ))}
        <p className={`flush ${total === table.seatsMax ? 'dim' : 'danger'}`}>{t('floor.partsSum', { total, seats: table.seatsMax })}</p>
        <ErrorNotice error={divide.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button variant="primary" disabled={divide.isPending || total !== table.seatsMax} onClick={() => divide.mutate()}>
            {t('floor.divide')}
          </Button>
        </div>
      </div>
    </Sheet>
  )
}

const LETTERS = ['A', 'B', 'C', 'D', 'E', 'F']

const evenly = (seats: number, parts: number): number[] =>
  Array.from({ length: parts }, (_, index) => Math.floor(seats / parts) + (index < seats % parts ? 1 : 0))
