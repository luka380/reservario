import { useState } from 'react'
import { Link } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { timeline } from '@/api/history'
import { menus } from '@/api/menu'
import { pos } from '@/api/pos'
import { schedules } from '@/api/schedules'
import { Entries } from '@/components/TimelineOf'
import { Badge, Loaded, Page, Panel, Tabs } from '@/components/ui'
import { useBookings, useFloorPlan } from '@/features/staff/useFloor'
import { addDays, isoOf, todayIn } from '@/lib/dates'
import { formatDay, formatMoney, formatQuantity, minorOf, money, people } from '@/lib/format'
import { Closed } from '@/routes/Closed'
import { useHere, useServiceDate } from '@/routes/here'
import type { Takings } from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'
import { Publishing } from './Publishing'

const LATEST = 8

export default function Overview() {
  const { t } = useTranslation()
  const { restaurant, id, slug, timezone, can } = useHere()
  const closed = restaurant.status === 'RETIRED'
  const latest = useQuery({
    queryKey: ['timeline', id, 'latest'],
    enabled: can('timeline:read'),
    queryFn: () => timeline.latest(id, LATEST),
  })
  return (
    <Page title={restaurant.name} subtitle={[restaurant.addressLine, restaurant.city].filter(Boolean).join(', ')}>
      {closed ? <Closed /> : restaurant.status !== 'ACTIVE' && <Setup />}
      {!closed && <TodayFigures />}
      {can('report:view') && <Figures />}
      {can('timeline:read') && (
        <Panel title={t('overview.latest')} actions={<Link to={`/uprava/${slug}/istorija`}>{t('pages.history')}</Link>}>
          <Loaded query={latest}>
            {({ entries }) => (entries.length === 0 ? <p className="dim flush">{t('history.empty')}</p> : <Entries entries={entries} timezone={timezone} />)}
          </Loaded>
        </Panel>
      )}
    </Page>
  )
}

/** What is left to do before guests can book, in the order it is easiest to do in. */
function Setup() {
  const { t } = useTranslation()
  const { id, slug, timezone } = useHere()
  const today = todayIn(timezone)
  const plan = useFloorPlan()
  const rules = useQuery({ queryKey: ['schedule-plans', id], queryFn: () => schedules.plans(id) })
  const days = useQuery({ queryKey: ['days', id, today, 'setup'], queryFn: () => schedules.days(id, today, addDays(today, 59)) })
  const setup = useQuery({ queryKey: ['menu-setup', id], queryFn: () => menus.setup(id) })

  const hasTables = plan.data?.tables.some((table) => table.status === 'ACTIVE')
  const hasHours = rules.data?.plans.some((each) => each.rules.length > 0)
  const isPublished = days.data?.days.some((day) => day.status === 'OPEN')
  const hasMenu = setup.data?.menus.some((menu) => menu.status === 'ACTIVE')
  const steps: [string, string, boolean | undefined, boolean][] = [
    ['tables', 'sala', hasTables, true],
    ['hours', 'raspored', hasHours, true],
    ['days', 'raspored', isPublished, true],
    ['menu', 'jelovnik', hasMenu, false],
    ['details', 'podesavanja', undefined, false],
    ['staff', 'osoblje', undefined, false],
  ]
  return (
    <Panel title={t('overview.setup')}>
      <p className="dim">{t('overview.setupHint')}</p>
      <ol className="list list--tight">
        {steps.map(([key, path, done, required]) => (
          <li key={key} className="row row--between">
            <span>
              <Link to={`/uprava/${slug}/${path}`}>{t(`overview.step.${key}`)}</Link> <span className="dim small">{t(`overview.stepHint.${key}`)}</span>
            </span>
            {done ? <Badge tone="ok">{t('overview.done')}</Badge> : <Badge tone={required ? 'warn' : undefined}>{t(required ? 'overview.needed' : 'overview.useful')}</Badge>}
          </li>
        ))}
      </ol>
      <Publishing ready={Boolean(hasTables && isPublished)} />
    </Panel>
  )
}

const Stat = ({ label, value }: { label: string; value: string }) => (
  <div className="stat">
    <div className="stat__value">{value}</div>
    <div className="dim small">{label}</div>
  </div>
)

function TodayFigures() {
  const { t } = useTranslation()
  const { can } = useHere()
  const date = useServiceDate()
  const bookings = useBookings(date)
  const plan = useFloorPlan()
  if (!can('reservation:read')) return null
  return (
    <Loaded query={bookings}>
      {({ reservations }) => {
        const coming = reservations.filter((reservation) => ['CONFIRMED', 'SEATED', 'COMPLETED'].includes(reservation.status))
        const covers = coming.reduce((sum, reservation) => sum + reservation.partySize, 0)
        const seated = reservations.filter((reservation) => reservation.status === 'SEATED').reduce((sum, reservation) => sum + reservation.partySize, 0)
        const seats = (plan.data?.tables ?? []).filter((table) => table.status === 'ACTIVE').reduce((sum, table) => sum + table.seatsMax, 0)
        return (
          <div className="tiles">
            <Stat label={t('overview.bookingsToday')} value={String(coming.length)} />
            <Stat label={t('overview.coversToday')} value={String(covers)} />
            <Stat label={t('overview.seatedNow')} value={seats > 0 ? `${seated} / ${seats}` : String(seated)} />
            <Stat label={t('overview.noShows')} value={String(reservations.filter((reservation) => reservation.status === 'NO_SHOW').length)} />
          </div>
        )
      }}
    </Loaded>
  )
}

function Figures() {
  const { t } = useTranslation()
  const { id } = useHere()
  const today = useServiceDate()
  const [span, setSpan] = useState<'1' | '7' | '30'>('7')
  const from = addDays(today, 1 - Number(span))
  const takings = useQuery({ queryKey: ['takings', id, from, today], queryFn: () => pos.takings(id, from, today) })
  return (
    <Panel title={t('overview.takings')}>
      <div className="stack">
        <Tabs
          label={t('overview.takings')}
          value={span}
          onChange={setSpan}
          tabs={[
            ['1', t('app.today')],
            ['7', t('overview.days', { count: 7 })],
            ['30', t('overview.days', { count: 30 })],
          ]}
        />
        <Loaded query={takings}>{(found) => <Report takings={found} />}</Loaded>
      </div>
    </Panel>
  )
}

function Report({ takings }: { takings: Takings }) {
  const { t } = useTranslation()
  const { currency } = useHere()
  const revenue = takings.days.reduce((sum, day) => sum + minorOf(day.revenue), 0)
  const guests = takings.days.reduce((sum, day) => sum + day.guests, 0)
  const sessions = takings.days.reduce((sum, day) => sum + day.sessions, 0)
  const best = Math.max(1, ...takings.days.map((day) => minorOf(day.revenue)))
  return (
    <>
      <div className="tiles">
        <Stat label={t('overview.revenue')} value={formatMoney(money(revenue, currency))} />
        <Stat label={t('overview.parties')} value={`${sessions} · ${people(guests)}`} />
        <Stat label={t('overview.perGuest')} value={formatMoney(money(guests > 0 ? Math.round(revenue / guests) : 0, currency))} />
      </div>
      {takings.days.length > 1 && (
        <ul className="list bars" aria-label={t('overview.byDay')}>
          {takings.days.map((day) => (
            <li key={isoOf(day.date)}>
              <span>{formatDay(isoOf(day.date), 'short')}</span>
              <span>
                <span className="bars__bar" style={{ display: 'block', width: `${(minorOf(day.revenue) / best) * 100}%` }} />
              </span>
              <span className="num">{formatMoney(day.revenue)}</span>
            </li>
          ))}
        </ul>
      )}
      {sessions === 0 ? (
        <p className="dim flush">{t('overview.nothingYet')}</p>
      ) : (
        <div className="split split--even">
          <div>
            <h3>{t('overview.byMethod')}</h3>
            <dl className="facts facts--money">
              {takings.methods.map((method) => (
                <div key={method.method} className="facts__row">
                  <dt>{t(`till.method.${method.method}`)}</dt>
                  <dd>{formatMoney(method.amount)}</dd>
                </div>
              ))}
            </dl>
          </div>
          <div>
            <h3>{t('overview.bestSellers')}</h3>
            <dl className="facts facts--money">
              {takings.bestSellers.map((item) => (
                <div key={item.itemName} className="facts__row">
                  <dt>
                    {formatQuantity(item.quantity)}× {item.itemName}
                  </dt>
                  <dd>{formatMoney(item.amount)}</dd>
                </div>
              ))}
            </dl>
          </div>
        </div>
      )}
    </>
  )
}
