import { Link } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { booking } from '@/api/endpoints'
import { formatDateTime, instantOf, people } from '@/lib/format'
import { ErrorNotice, Panel, Spinner } from '@/components/ui'

export default function MyReservations() {
  const { t } = useTranslation()
  const { data, isPending, error } = useQuery({
    queryKey: ['my-reservations'],
    queryFn: () => booking.mine(),
  })

  if (isPending) return <Spinner />
  if (error) return <ErrorNotice error={error} />

  return (
    <div style={{ maxWidth: 720, margin: '0 auto', padding: 'var(--sp-5)', display: 'grid', gap: 'var(--sp-3)' }}>
      <h1 style={{ fontSize: 'var(--fs-xl)', margin: 0 }}>{t('nav.myReservations')}</h1>
      {data!.reservations.length === 0 && <p style={{ color: 'var(--c-text-dim)' }}>{t('reservation.empty')}</p>}
      {data!.reservations.map((reservation) => (
        <Link key={reservation.id?.value} to={`/rezervacija/${reservation.code}`} style={{ textDecoration: 'none', color: 'inherit' }}>
          <Panel>
            <div style={{ display: 'flex', justifyContent: 'space-between', gap: 'var(--sp-3)' }}>
              <div>
                <strong>{reservation.code}</strong>
                <p style={{ margin: 'var(--sp-1) 0 0', color: 'var(--c-text-dim)' }}>
                  {/* The guest's own timezone is the right one here: they are looking at a
                      list across restaurants, and each row already names its restaurant. */}
                  {formatDateTime(instantOf(reservation.seatingAt), Intl.DateTimeFormat().resolvedOptions().timeZone)}
                  {' · '}
                  {people(reservation.partySize)}
                </p>
              </div>
              <span style={{ color: 'var(--c-text-dim)' }}>
                {t(`reservation.status.${reservation.status}`, { defaultValue: reservation.status })}
              </span>
            </div>
          </Panel>
        </Link>
      ))}
    </div>
  )
}
