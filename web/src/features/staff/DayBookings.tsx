import { useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { ReservationBadge } from '@/components/ReservationBadge'
import { Button, Empty, Field, Loaded, Page } from '@/components/ui'
import { addDays, instantOf, msOf } from '@/lib/dates'
import { formatDay, formatTime, people } from '@/lib/format'
import { fold } from '@/lib/text'
import { useHere, useServiceDate } from '@/routes/here'
import type { Reservation } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'
import { NewBookingSheet } from './NewBookingSheet'
import { ReservationSheet } from './ReservationSheet'
import { useBookings } from './useFloor'

const STATUSES = ['CONFIRMED', 'SEATED', 'COMPLETED', 'CANCELLED', 'NO_SHOW']

/** The book for one day. */
export default function DayBookings() {
  const { t } = useTranslation()
  const { can } = useHere()
  const today = useServiceDate()
  const [search, setSearch] = useSearchParams()
  const date = search.get('datum') || today
  const [text, setText] = useState('')
  const [status, setStatus] = useState('')
  const [openId, setOpenId] = useState<string | null>(null)
  const [adding, setAdding] = useState(false)
  const bookings = useBookings(date)
  const show = (day: string) => setSearch(day === today ? {} : { datum: day }, { replace: true })

  return (
    <Page
      title={t('pages.bookings')}
      subtitle={formatDay(date)}
      actions={
        <Button variant="primary" disabledReason={!can('reservation:create') && t('errors.PERMISSION_DENIED')} onClick={() => setAdding(true)}>
          {t('bookings.new')}
        </Button>
      }
    >
      <div className="row">
        <Button aria-label={t('app.previousDay')} onClick={() => show(addDays(date, -1))}>
          ‹
        </Button>
        <input aria-label={t('booking.date')} className="input input--auto" type="date" value={date} onChange={(e) => e.target.value && show(e.target.value)} />
        <Button aria-label={t('app.nextDay')} onClick={() => show(addDays(date, 1))}>
          ›
        </Button>
        {date !== today && <Button onClick={() => show(today)}>{t('app.today')}</Button>}
      </div>
      <div className="pair">
        <Field label={t('app.search')}>
          <input className="input" type="search" placeholder={t('bookings.searchHint')} value={text} onChange={(e) => setText(e.target.value)} />
        </Field>
        <Field label={t('bookings.status')}>
          <select className="input" value={status} onChange={(e) => setStatus(e.target.value)}>
            <option value="">{t('app.all')}</option>
            {STATUSES.map((key) => (
              <option key={key} value={key}>
                {t(`reservation.status.${key}`)}
              </option>
            ))}
          </select>
        </Field>
      </div>

      <Loaded query={bookings}>
        {({ reservations }) => {
          const found = reservations
            .filter((reservation) => (!status || reservation.status === status) && matches(reservation, text))
            .sort((a, b) => msOf(a.seatingAt) - msOf(b.seatingAt))
          const open = reservations.find((reservation) => reservation.id?.value === openId)
          return (
            <>
              <Summary reservations={reservations} />
              {found.length === 0 ? (
                <Empty title={t(reservations.length === 0 ? 'bookings.none' : 'bookings.noMatch')} />
              ) : (
                <ul className="panel panel--rows plain">
                  {found.map((reservation) => (
                    <li key={reservation.id?.value}>
                      <Row reservation={reservation} onOpen={() => setOpenId(reservation.id!.value)} />
                    </li>
                  ))}
                </ul>
              )}
              {open && <ReservationSheet reservation={open} onClose={() => setOpenId(null)} />}
            </>
          )
        }}
      </Loaded>
      {adding && <NewBookingSheet date={date} onClose={() => setAdding(false)} />}
    </Page>
  )
}

const matches = (reservation: Reservation, text: string) =>
  fold([reservation.contactName, reservation.contactPhone, reservation.contactEmail, reservation.code, ...reservation.tableLabels].join(' ')).includes(
    fold(text.trim()),
  )

function Summary({ reservations }: { reservations: Reservation[] }) {
  const { t } = useTranslation()
  const coming = reservations.filter((reservation) => !['CANCELLED', 'NO_SHOW'].includes(reservation.status))
  const guests = coming.reduce((sum, reservation) => sum + reservation.partySize, 0)
  return <p className="dim flush">{t('bookings.summary', { count: coming.length, guests: people(guests) })}</p>
}

function Row({ reservation, onOpen }: { reservation: Reservation; onOpen: () => void }) {
  const { t } = useTranslation()
  const { timezone } = useHere()
  return (
    <button type="button" className="row-button row row--between" onClick={onOpen}>
      <span className="row grow">
        <strong className="num large">{formatTime(instantOf(reservation.seatingAt), timezone)}</strong>
        <span className="grow break">
          {reservation.contactName || t('reservation.walkIn')}
          <span className="dim small">
            {' '}
            · {people(reservation.partySize)} · {reservation.tableLabels.join(' + ')}
          </span>
          {(reservation.guestNote || reservation.staffNote) && (
            <span className="dim small note">{[reservation.guestNote, reservation.staffNote].filter(Boolean).join(' · ')}</span>
          )}
        </span>
      </span>
      <ReservationBadge status={reservation.status} />
    </button>
  )
}
