import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { Badge, Button, ButtonLink, Empty, ErrorNotice, Page, Spinner } from '@/components/ui'
import { instantOf, msOf } from '@/lib/dates'
import { formatDay, formatTime, people, zoneDiffers } from '@/lib/format'
import type { StreamState } from '@/lib/useEventStream'
import { useHere } from '@/routes/here'
import type { Reservation } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'
import { FloorList, FloorPlanView, Legend } from './FloorPlanView'
import { NewBookingSheet } from './NewBookingSheet'
import { ReservationSheet } from './ReservationSheet'
import { SelectedTables } from './SelectedTables'
import { useFloor } from './useFloor'

/** How far ahead the arrivals are shown. */
const AHEAD = 3 * 60 * 60_000
/** A phone shows a list of tables to begin with; the plan is one press away. */
const NARROW = 700

type View = 'plan' | 'list'

export default function Floor() {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const { slug, live, timezone, can } = useHere()
  const { date, now, units, plan, reservations, error, retry } = useFloor()
  const [view, setView] = useState<View>(() => (window.innerWidth < NARROW ? 'list' : 'plan'))
  const [areaId, setAreaId] = useState<string | null>(null)
  const [selected, setSelected] = useState<string[]>([])
  const [openId, setOpenId] = useState<string | null>(null)
  const [booking, setBooking] = useState(false)

  if (!units || !plan) return <Page width="wide">{error ? <ErrorNotice error={error} onRetry={retry} /> : <Spinner />}</Page>

  const areas = plan.areas.filter((area) => units.some((unit) => unit.table.areaId?.value === area.id?.value))
  const shown = areaId ? units.filter((unit) => unit.table.areaId?.value === areaId) : units
  const arrivals = reservations
    .filter((reservation) => reservation.status === 'CONFIRMED' && msOf(reservation.seatingAt) < now + AHEAD)
    .sort((a, b) => msOf(a.seatingAt) - msOf(b.seatingAt))
  const later = reservations.filter((reservation) => reservation.status === 'CONFIRMED' && !arrivals.includes(reservation))
  const nextAt = Math.min(...later.map((reservation) => msOf(reservation.seatingAt)))
  const open = reservations.find((reservation) => reservation.id?.value === openId)
  const toggle = (unitId: string) =>
    setSelected((before) => (before.includes(unitId) ? before.filter((other) => other !== unitId) : [...before, unitId]))

  return (
    <Page
      width="wide"
      title={t('pages.floor')}
      subtitle={`${formatDay(date)}${zoneDiffers(timezone) ? ` · ${t('booking.localTime')}` : ''}`}
      actions={
        <>
          <Live state={live} />
          {can('reservation:create') && <Button onClick={() => setBooking(true)}>{t('bookings.new')}</Button>}
          <Button onClick={() => setView(view === 'plan' ? 'list' : 'plan')}>{t(view === 'plan' ? 'floor.asList' : 'floor.asPlan')}</Button>
        </>
      }
    >
      <ErrorNotice error={error} onRetry={retry} />
      <section aria-label={t('floor.arrivals')} className="stack stack--tight">
        <h2 className="flush small dim">{t('floor.arrivals')}</h2>
        {arrivals.length === 0 ? (
          <p className="dim flush">{later.length > 0 ? t('floor.laterArrivals', { time: formatTime(nextAt, timezone) }) : t('floor.noArrivals')}</p>
        ) : (
          <div className="rail">
            {arrivals.map((reservation) => (
              <Arrival key={reservation.id?.value} reservation={reservation} late={msOf(reservation.seatingAt) < now} onOpen={() => setOpenId(reservation.id!.value)} />
            ))}
          </div>
        )}
      </section>

      {units.length === 0 ? (
        <Empty title={t('floor.noTables')} hint={t('floor.noTablesHint')}>
          {can('floorplan:manage') && (
            <ButtonLink variant="primary" to={`/uprava/${slug}/sala`}>
              {t('floor.drawPlan')}
            </ButtonLink>
          )}
        </Empty>
      ) : (
        <>
          {areas.length > 1 && (
            <div className="row" role="group" aria-label={t('booking.area')}>
              <Button small aria-pressed={areaId === null} onClick={() => setAreaId(null)}>
                {t('floor.allAreas')}
              </Button>
              {areas.map((area) => (
                <Button key={area.id?.value} small aria-pressed={areaId === area.id?.value} onClick={() => setAreaId(area.id!.value)}>
                  {area.name}
                </Button>
              ))}
            </div>
          )}
          <div className="split">
            <div className="stack">
              {view === 'plan' ? (
                <FloorPlanView units={shown} selected={selected} onToggle={toggle} />
              ) : (
                <FloorList units={shown} plan={plan} selected={selected} onToggle={toggle} />
              )}
              <Legend />
            </div>
            <aside className="split__side">
              <SelectedTables
                units={units.filter((unit) => selected.includes(unit.id))}
                now={now}
                onClear={() => setSelected([])}
                onOpen={setOpenId}
                onSession={(sessionId) => void navigate(`/sala/${slug}/sto/${sessionId}`)}
              />
            </aside>
          </div>
        </>
      )}
      {open && <ReservationSheet reservation={open} onClose={() => setOpenId(null)} />}
      {booking && <NewBookingSheet date={date} onClose={() => setBooking(false)} />}
    </Page>
  )
}

function Arrival({ reservation, late, onOpen }: { reservation: Reservation; late: boolean; onOpen: () => void }) {
  const { t } = useTranslation()
  const { timezone } = useHere()
  return (
    <button type="button" className={`rail__card${late ? ' rail__card--late' : ''}`} onClick={onOpen}>
      <span className="row row--between">
        <strong className="num">{formatTime(instantOf(reservation.seatingAt), timezone)}</strong>
        {late ? <Badge tone="warn">{t('floor.late')}</Badge> : <span className="dim">{reservation.tableLabels.join('+')}</span>}
      </span>
      <div>{reservation.contactName}</div>
      <div className="small dim">{people(reservation.partySize)}</div>
      {reservation.tableReadyAt && <Badge tone="ok">{t('floor.told')}</Badge>}
    </button>
  )
}

const LIVE = { live: 'floor.live', delayed: 'floor.delayed', connecting: 'floor.reconnecting', reconnecting: 'floor.reconnecting' }

function Live({ state }: { state: StreamState }) {
  const { t } = useTranslation()
  return (
    <span role="status" className={`small ${state === 'live' ? 'ok' : 'warn'}`}>
      ● {t(LIVE[state])}
    </span>
  )
}
