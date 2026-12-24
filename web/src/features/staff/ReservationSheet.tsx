import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { booking } from '@/api/booking'
import { at } from '@/api/request'
import { ReservationBadge } from '@/components/ReservationBadge'
import { SlotPicker } from '@/components/SlotPicker'
import { TimelineOf } from '@/components/TimelineOf'
import { Badge, Button, ButtonLink, Confirm, ErrorNotice, Field, Loaded, NumberInput, Sheet } from '@/components/ui'
import { instantOf, isoOf, msOf } from '@/lib/dates'
import { formatDateTime, formatTime, people } from '@/lib/format'
import { useNow } from '@/lib/useNow'
import { useAction, useHere } from '@/routes/here'
import type { Reservation } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'
import { BIGGEST_PARTY, isFree } from './floorModel'
import { NoBill } from './NoBill'
import { TablePicker } from './TablePicker'
import { useDayGrid, useFloorPlan, useOpenSessions } from './useFloor'
import { FLOOR } from './stale'


type Asking = 'cancel' | 'no-show' | 'change' | 'tables' | null

/** One booking and everything the staff can do about it. */
export function ReservationSheet({ reservation, onClose }: { reservation: Reservation; onClose: () => void }) {
  const { t } = useTranslation()
  const { id: restaurantId, slug, timezone, can } = useHere()
  const now = useNow()
  const [asking, setAsking] = useState<Asking>(null)
  const sessions = useOpenSessions()
  const id = reservation.id!.value
  const session = sessions.data?.sessions.find((open) => open.reservationId?.value === id)

  const after = { stale: FLOOR, onDone: () => setAsking(null) }
  const seat = useAction(() => booking.seat(id), after)
  const complete = useAction(() => booking.complete(id), after)
  const noShow = useAction(() => booking.noShow(id), after)
  const reinstate = useAction(() => booking.reinstate(id), after)
  const tableReady = useAction(() => booking.tableReady(id), after)
  const cancel = useAction((reason: string) => booking.cancel(id, { reason }), after)
  const [reason, setReason] = useState('')

  const { status, guest } = reservation
  const confirmed = status === 'CONFIRMED'
  const seated = status === 'SEATED'
  const due = msOf(reservation.seatingAt) <= now
  const refused = t('errors.PERMISSION_DENIED')
  const error = seat.error ?? complete.error ?? reinstate.error ?? tableReady.error

  return (
    <Sheet title={reservation.contactName || t('reservation.walkIn')} onClose={onClose}>
      <div className="stack">
        <div className="row">
          <ReservationBadge status={status} />
          <Badge>{t(`reservation.source.${reservation.source}`)}</Badge>
          {reservation.tableReadyAt && confirmed && (
            <Badge tone="ok">{t('reservation.told', { time: formatTime(instantOf(reservation.tableReadyAt), timezone) })}</Badge>
          )}
          {guest && guest.noShowCount > 0 && <Badge tone="warn">{t('guests.noShows', { count: guest.noShowCount })}</Badge>}
          {guest?.tags.map((tag) => <Badge key={tag}>{tag}</Badge>)}
        </div>
        <dl className="facts">
          <dt>{t('booking.step.time')}</dt>
          <dd>
            {formatDateTime(instantOf(reservation.seatingAt), timezone)} – {formatTime(instantOf(reservation.endsAt), timezone)}
            {reservation.seatedAt && reservation.heldUntil && (
              <div className="small dim">
                {t('reservation.sinceUntil', {
                  since: formatTime(instantOf(reservation.seatedAt), timezone),
                  until: formatTime(instantOf(reservation.heldUntil), timezone),
                })}
              </div>
            )}
          </dd>
          <dt>{t('booking.partySize')}</dt>
          <dd>{people(reservation.partySize)}</dd>
          <dt>{t('booking.tables')}</dt>
          <dd>{reservation.tableLabels.join(' + ')}</dd>
          <dt>{t('booking.code')}</dt>
          <dd>{reservation.code}</dd>
          {reservation.contactPhone && (
            <>
              <dt>{t('booking.phone')}</dt>
              <dd>
                <a href={`tel:${reservation.contactPhone}`}>{reservation.contactPhone}</a>
              </dd>
            </>
          )}
          {reservation.contactEmail && (
            <>
              <dt>{t('booking.email')}</dt>
              <dd>{reservation.contactEmail}</dd>
            </>
          )}
          {reservation.occasion && (
            <>
              <dt>{t('reservation.occasion')}</dt>
              <dd>{reservation.occasion}</dd>
            </>
          )}
          {reservation.guestNote && (
            <>
              <dt>{t('reservation.guestNote')}</dt>
              <dd>{reservation.guestNote}</dd>
            </>
          )}
          {reservation.cancelReason && (
            <>
              <dt>{t('reservation.reason')}</dt>
              <dd>{reservation.cancelReason}</dd>
            </>
          )}
          {reservation.staffNote && (
            <>
              <dt>{t('reservation.staffNote')}</dt>
              <dd>{reservation.staffNote}</dd>
            </>
          )}
          {guest?.note && (
            <>
              <dt>{t('guests.note')}</dt>
              <dd>{guest.note}</dd>
            </>
          )}
        </dl>
        <NoBill party={reservation} />
        <ErrorNotice error={error} />

        <div className="row">
          {confirmed && (
            <Button variant="primary" disabled={seat.isPending} disabledReason={!can('reservation:seat') && refused} onClick={() => seat.mutate()}>
              {t('reservation.seat')}
            </Button>
          )}
          {session && (
            <ButtonLink variant="primary" to={`/sala/${slug}/sto/${session.id!.value}`}>
              {t('floor.openBill')}
            </ButtonLink>
          )}
          {seated && (
            <Button disabled={complete.isPending} disabledReason={!can('reservation:seat') && refused} onClick={() => complete.mutate()}>
              {t('reservation.complete')}
            </Button>
          )}
          {confirmed && (
            <Button disabled={tableReady.isPending} disabledReason={!can('reservation:seat') && refused} onClick={() => tableReady.mutate()}>
              {t('reservation.tableReady')}
            </Button>
          )}
          {(confirmed || seated) && (
            <>
              <Button disabledReason={!can('reservation:assign') && refused} onClick={() => setAsking('tables')}>
                {t('reservation.moveTables')}
              </Button>
              <Button disabledReason={!can('reservation:modify') && refused} onClick={() => setAsking('change')}>
                {t('reservation.change')}
              </Button>
            </>
          )}
          {confirmed && due && (
            <Button disabledReason={!can('reservation:modify') && refused} onClick={() => setAsking('no-show')}>
              {t('reservation.noShow')}
            </Button>
          )}
          {confirmed && (
            <Button variant="danger" disabledReason={!can('reservation:cancel') && refused} onClick={() => setAsking('cancel')}>
              {t('reservation.cancel')}
            </Button>
          )}
          {status === 'NO_SHOW' && msOf(reservation.endsAt) > now && (
            <Button disabled={reinstate.isPending} disabledReason={!can('reservation:modify') && refused} onClick={() => reinstate.mutate()}>
              {t('reservation.reinstate')}
            </Button>
          )}
        </div>

        {can('timeline:read') && <TimelineOf restaurantId={restaurantId} streamType="RESERVATION" streamId={id} timezone={timezone} />}
      </div>

      {asking === 'no-show' && (
        <Confirm
          title={t('reservation.noShowTitle')}
          confirm={t('reservation.noShow')}
          busy={noShow.isPending}
          error={noShow.error}
          onConfirm={() => noShow.mutate()}
          onClose={() => setAsking(null)}
        >
          <p className="flush">{t('reservation.noShowBody')}</p>
        </Confirm>
      )}
      {asking === 'cancel' && (
        <Confirm
          title={t('reservation.cancelTitle')}
          confirm={t('reservation.cancel')}
          busy={cancel.isPending}
          error={cancel.error}
          onConfirm={() => cancel.mutate(reason)}
          onClose={() => setAsking(null)}
        >
          <Field label={t('reservation.reason')} hint={t('reservation.reasonHint')}>
            <input className="input" maxLength={500} value={reason} onChange={(e) => setReason(e.target.value)} />
          </Field>
        </Confirm>
      )}
      {asking === 'change' && <ChangeSheet reservation={reservation} onClose={() => setAsking(null)} />}
      {asking === 'tables' && <MoveSheet reservation={reservation} onClose={() => setAsking(null)} />}
    </Sheet>
  )
}

/** Another time, party or note. A party already at the table keeps its time. */
function ChangeSheet({ reservation, onClose }: { reservation: Reservation; onClose: () => void }) {
  const { t } = useTranslation()
  const { id: restaurantId, timezone } = useHere()
  const [date, setDate] = useState(isoOf(reservation.businessDate))
  const [form, setForm] = useState({
    seatingAt: instantOf(reservation.seatingAt)!,
    partySize: reservation.partySize,
    guestNote: reservation.guestNote,
    staffNote: reservation.staffNote,
  })
  const save = useAction(
    () =>
      booking.change(reservation.id!.value, {
        ...form,
        seatingAt: at(form.seatingAt),
        expectedVersion: reservation.version,
      }),
    { stale: FLOOR, onDone: onClose },
  )
  const seated = reservation.status === 'SEATED'

  return (
    <Sheet title={t('reservation.change')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <div className="pair">
          {!seated && (
            <Field label={t('booking.date')}>
              <input className="input" type="date" required value={date} onChange={(e) => setDate(e.target.value)} />
            </Field>
          )}
          <Field label={t('booking.partySize')}>
            <NumberInput required min={1} max={BIGGEST_PARTY} value={form.partySize} onChange={(value) => setForm({ ...form, partySize: value })} />
          </Field>
        </div>
        {!seated && (
          <>
            <p>
              {t('reservation.newTime')}: <strong>{formatDateTime(form.seatingAt, timezone)}</strong>
            </p>
            <SlotPicker
              forStaff
              restaurantId={restaurantId}
              timezone={timezone}
              date={date}
              partySize={form.partySize}
              onPick={(offer) => setForm({ ...form, seatingAt: instantOf(offer.seatingAt)! })}
            />
          </>
        )}
        <Field label={t('reservation.guestNote')}>
          <textarea className="input" maxLength={500} value={form.guestNote} onChange={(e) => setForm({ ...form, guestNote: e.target.value })} />
        </Field>
        <Field label={t('reservation.staffNote')} hint={t('reservation.staffNoteHint')}>
          <textarea className="input" maxLength={500} value={form.staffNote} onChange={(e) => setForm({ ...form, staffNote: e.target.value })} />
        </Field>
        <ErrorNotice error={save.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={save.isPending}>
            {t('app.save')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}

/** Other tables for a party, before or after they have sat down. Their bill goes with them. */
export function MoveSheet({ reservation, onClose }: { reservation: Reservation; onClose: () => void }) {
  const { t } = useTranslation()
  const now = useNow()
  const plan = useFloorPlan()
  const grid = useDayGrid(isoOf(reservation.businessDate))
  const [unitIds, setUnitIds] = useState(reservation.tableUnitIds.map((unit) => unit.value))
  const move = useAction(() => booking.assignTables(reservation.id!.value, unitIds), {
    stale: [...FLOOR, 'session'],
    onDone: onClose,
  })
  const seated = reservation.status === 'SEATED'
  // Somebody already eating needs the other table from now on, not from when they came.
  const from = seated ? now : msOf(reservation.seatingAt)
  const to = seated ? now + 1 : msOf(reservation.endsAt)

  return (
    <Sheet title={t('reservation.moveTables')} onClose={onClose}>
      <div className="stack">
        <p className="dim flush">{t('reservation.moveHint', { party: people(reservation.partySize) })}</p>
        <Loaded query={plan}>
          {(floor) => (
            <TablePicker
              plan={floor}
              value={unitIds}
              onChange={setUnitIds}
              isFree={(unitId) => isFree(grid.data, unitId, from, to, reservation.id!.value)}
            />
          )}
        </Loaded>
        <ErrorNotice error={move.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button variant="primary" disabled={move.isPending || unitIds.length === 0} onClick={() => move.mutate()}>
            {t('reservation.moveTables')}
          </Button>
        </div>
      </div>
    </Sheet>
  )
}
