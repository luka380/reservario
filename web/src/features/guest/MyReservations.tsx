import { Link } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { booking } from '@/api/booking'
import { ReservationBadge } from '@/components/ReservationBadge'
import { ButtonLink, Empty, Loaded, Page } from '@/components/ui'
import { instantOf, msOf } from '@/lib/dates'
import { formatDateTime, people } from '@/lib/format'
import { useNow } from '@/lib/useNow'
import type { Reservation } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'

export default function MyReservations() {
  const { t } = useTranslation()
  const mine = useQuery({ queryKey: ['my-reservations'], queryFn: booking.mine })
  return (
    <Page title={t('nav.myReservations')}>
      <Loaded query={mine}>
        {({ reservations }) =>
          reservations.length === 0 ? (
            <Empty title={t('reservation.none')} hint={t('reservation.noneHint')}>
              <ButtonLink to="/" variant="primary">
                {t('reservation.findRestaurant')}
              </ButtonLink>
            </Empty>
          ) : (
            <Bookings reservations={reservations} />
          )
        }
      </Loaded>
    </Page>
  )
}

function Bookings({ reservations }: { reservations: Reservation[] }) {
  const { t } = useTranslation()
  const now = useNow()
  const ahead = (reservation: Reservation) =>
    reservation.status === 'SEATED' || (reservation.status === 'CONFIRMED' && msOf(reservation.endsAt) > now)
  const upcoming = reservations.filter(ahead).sort((a, b) => msOf(a.seatingAt) - msOf(b.seatingAt))
  const past = reservations.filter((r) => !ahead(r)).sort((a, b) => msOf(b.seatingAt) - msOf(a.seatingAt))

  return (
    <>
      {[
        { title: t('reservation.upcoming'), list: upcoming },
        { title: t('reservation.past'), list: past },
      ]
        .filter(({ list }) => list.length > 0)
        .map(({ title, list }) => (
          <section key={title} className="stack">
            <h2 className="flush large">{title}</h2>
            {list.map((reservation) => (
              <Row key={reservation.code} reservation={reservation} />
            ))}
          </section>
        ))}
    </>
  )
}

function Row({ reservation }: { reservation: Reservation }) {
  const place = reservation.place!
  return (
    <Link className="panel row row--between" to={`/rezervacija/${reservation.code}`}>
      <div>
        <strong>{place.name}</strong>
        <div className="dim">
          {formatDateTime(instantOf(reservation.seatingAt), place.timezone)} · {people(reservation.partySize)}
        </div>
      </div>
      <div className="row">
        <span className="small dim">{reservation.code}</span>
        <ReservationBadge status={reservation.status} />
      </div>
    </Link>
  )
}
