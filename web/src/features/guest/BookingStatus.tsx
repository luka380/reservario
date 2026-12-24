import { useState } from 'react'
import { useLocation, useNavigate, useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { booking } from '@/api/booking'
import { isStatus } from '@/api/problem'
import { at } from '@/api/request'
import { restaurants } from '@/api/restaurants'
import { useSession } from '@/auth/session'
import { ReservationBadge } from '@/components/ReservationBadge'
import { SlotPicker } from '@/components/SlotPicker'
import { Button, ButtonLink, Confirm, ErrorNotice, Field, Loaded, NumberInput, Page, Panel, Sheet } from '@/components/ui'
import { addDays, instantOf, isoOf, msOf, todayIn } from '@/lib/dates'
import { formatDateTime, formatTime, people, zoneDiffers } from '@/lib/format'
import { useNow } from '@/lib/useNow'
import type { Restaurant } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import type { Reservation } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'
import { ProofForm } from './FindBooking'
import { keptProof } from './pending'

/** A guest's own booking, theirs by account or by knowing something else about it than the code. */
export default function BookingStatus() {
  const { code = '' } = useParams()
  return <Booking key={code} code={code} />
}

function Booking({ code }: { code: string }) {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const signedIn = useSession((s) => s.accessToken !== null)
  const [contact, setContact] = useState(() => keptProof(code) ?? '')

  const reservation = useQuery({
    queryKey: ['reservation', code],
    enabled: signedIn || contact !== '',
    queryFn: () => find(code, signedIn, contact),
  })
  const needsProof = (!signedIn && !contact) || isStatus(reservation.error, 401, 403, 404)

  if (needsProof) {
    return (
      <Page width="narrow" title={t('findBooking.title')}>
        <Panel title={code}>
          <ProofForm
            code={code}
            onFound={(foundCode) => {
              setContact(keptProof(foundCode) ?? '')
              void queryClient.resetQueries({ queryKey: ['reservation', code] })
              // Typed by hand it may differ in case or dashes from the code as it was given.
              if (foundCode !== code) void navigate(`/rezervacija/${foundCode}`, { replace: true })
            }}
          />
        </Panel>
      </Page>
    )
  }
  return (
    <Page width="narrow">
      <Loaded query={reservation}>{(found) => <Status found={found} contact={contact} />}</Loaded>
    </Page>
  )
}

async function find(code: string, signedIn: boolean, contact: string): Promise<Reservation> {
  if (!signedIn) return booking.lookup(code, contact)
  try {
    return await booking.get(code)
  } catch (failure) {
    // Made before signing in, or by somebody else in the party.
    if (contact && isStatus(failure, 403, 404)) return booking.lookup(code, contact)
    throw failure
  }
}

function Status({ found, contact }: { found: Reservation; contact: string }) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const justBooked = (useLocation().state as { justBooked?: boolean } | null)?.justBooked
  const now = useNow()
  const [asking, setAsking] = useState<'change' | 'cancel' | null>(null)
  const { name, timezone, phone, takesBookings } = found.place!
  // A hidden or closed restaurant has no page to ask. The booking says all that its guest needs.
  const place = useQuery({
    queryKey: ['restaurant', found.restaurantId!.value],
    enabled: takesBookings,
    queryFn: () => restaurants.get(found.restaurantId!.value),
  })
  const store = (reservation: Reservation) => {
    queryClient.setQueryData(['reservation', found.code], reservation)
    void queryClient.invalidateQueries({ queryKey: ['my-reservations'] })
    setAsking(null)
  }
  const cancel = useMutation({ mutationFn: () => booking.cancel(found.id!.value, { contact }), onSuccess: store })

  const open = found.status === 'CONFIRMED' && msOf(found.seatingAt) > now

  return (
    <>
      {justBooked && found.status === 'CONFIRMED' && (
        <div role="status" className="notice notice--ok">
          <strong>{t('booking.confirmed')}</strong>
          <p>{t(found.contactEmail ? 'booking.confirmedByEmail' : 'booking.keepCode')}</p>
        </div>
      )}
      <Panel title={name} actions={<ReservationBadge status={found.status} />}>
        <p className="code">{found.code}</p>
        <dl className="facts">
          <dt>{t('booking.step.time')}</dt>
          <dd>
            {formatDateTime(instantOf(found.seatingAt), timezone)}
            {found.status !== 'SEATED' && ` – ${formatTime(instantOf(found.endsAt), timezone)}`}
            {zoneDiffers(timezone) && <div className="small dim">{t('booking.localTime')}</div>}
          </dd>
          <dt>{t('booking.partySize')}</dt>
          <dd>{people(found.partySize)}</dd>
          <dt>{t('booking.tables')}</dt>
          <dd>{found.tableLabels.join(' + ')}</dd>
          <dt>{t('booking.name')}</dt>
          <dd>{found.contactName}</dd>
          {found.status === 'CANCELLED' && found.cancelReason && (
            <>
              <dt>{t('reservation.reason')}</dt>
              <dd>{found.cancelReason}</dd>
            </>
          )}
          {found.guestNote && (
            <>
              <dt>{t('booking.yourNote')}</dt>
              <dd>{found.guestNote}</dd>
            </>
          )}
        </dl>
        {open && !takesBookings && <p className="dim">{t(phone ? 'reservation.hiddenCall' : 'reservation.hidden', { phone })}</p>}
        {open ? (
          <div className="row row--end">
            <Button variant="danger" onClick={() => setAsking('cancel')}>
              {t('reservation.cancel')}
            </Button>
            {place.data && (
              <Button variant="primary" onClick={() => setAsking('change')}>
                {t('reservation.change')}
              </Button>
            )}
          </div>
        ) : (
          <div className="row row--between">
            <span className="dim">
              {found.status === 'CONFIRMED' && (phone ? t('reservation.callUs', { phone }) : t('reservation.started'))}
            </span>
            {place.data && <ButtonLink to={`/r/${place.data.slug}/rezervacija`}>{t('reservation.bookAgain')}</ButtonLink>}
          </div>
        )}
      </Panel>

      {asking === 'cancel' && (
        <Confirm
          title={t('reservation.cancelTitle')}
          confirm={t('reservation.cancel')}
          busy={cancel.isPending}
          error={cancel.error}
          onConfirm={() => cancel.mutate()}
          onClose={() => setAsking(null)}
        >
          <p className="flush">{t('reservation.cancelBody', { restaurant: name })}</p>
        </Confirm>
      )}
      {asking === 'change' && place.data && (
        <Change found={found} place={place.data} contact={contact} onChanged={store} onClose={() => setAsking(null)} />
      )}
    </>
  )
}

function Change({
  found,
  place,
  contact,
  onChanged,
  onClose,
}: {
  found: Reservation
  place: Restaurant
  contact: string
  onChanged: (reservation: Reservation) => void
  onClose: () => void
}) {
  const { t } = useTranslation()
  const { timezone } = place
  const original = instantOf(found.seatingAt)!
  const [date, setDate] = useState(isoOf(found.businessDate))
  const [partySize, setPartySize] = useState(found.partySize)
  const [seatingAt, setSeatingAt] = useState(original)
  const [note, setNote] = useState(found.guestNote)
  const save = useMutation({
    mutationFn: () =>
      booking.change(found.id!.value, {
        seatingAt: at(seatingAt),
        partySize,
        guestNote: note,
        expectedVersion: found.version,
        contact,
      }),
    onSuccess: onChanged,
  })
  const today = todayIn(timezone)

  return (
    <Sheet title={t('reservation.change')} onClose={onClose}>
      <div className="stack">
        <div className="pair">
          <Field label={t('booking.date')}>
            <input className="input" type="date" value={date} min={today} max={addDays(today, place.bookingHorizonDays)} onChange={(e) => setDate(e.target.value)} />
          </Field>
          <Field label={t('booking.partySize')}>
            <NumberInput min={place.minPartySize} max={place.maxPartySize} value={partySize} onChange={(value) => setPartySize(value)} />
          </Field>
        </div>
        <p className="flush">
          {t('reservation.newTime')}: <strong>{formatDateTime(seatingAt, timezone)}</strong>
        </p>
        <SlotPicker
          restaurantId={place.id!.value}
          timezone={timezone}
          date={date}
          partySize={partySize}
          onPick={(offer) => setSeatingAt(instantOf(offer.seatingAt)!)}
        />
        <Field label={t('booking.note')}>
          <textarea className="input" maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
        </Field>
        <ErrorNotice error={save.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button variant="primary" disabled={save.isPending} onClick={() => save.mutate()}>
            {t('reservation.saveChange')}
          </Button>
        </div>
      </div>
    </Sheet>
  )
}
