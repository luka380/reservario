import { Link, useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { booking, pos, restaurants } from '@/api/endpoints'
import { useCan } from '@/auth/permissions'
import { formatMoney, isoToday } from '@/lib/format'
import { create } from '@bufbuild/protobuf'
import { MoneySchema } from '@/api/gen/reservario/common/v1/common_pb.js'
import { ErrorNotice, Panel, Spinner } from '@/components/ui'

/** Where a manager lands: the day so far, and the way into everything else. */
export default function Overview() {
  const { slug = '' } = useParams()
  const { t } = useTranslation()

  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  const restaurantId = restaurant.data?.id?.value
  // Hoisted rather than called inside the links array: hooks must run in the same order on
  // every render, and a reader should not have to prove that an array literal preserves it.
  const canOrder = useCan('order:create', restaurantId)
  const canSchedule = useCan('schedule:write:template', restaurantId)
  const canFloorPlan = useCan('floorplan:manage', restaurantId)
  const canStaff = useCan('staff:read', restaurantId)
  const canMenu = useCan('menu:manage', restaurantId)
  const canTimeline = useCan('timeline:read', restaurantId)
  const canFloor = useCan('reservation:read', restaurantId)

  const reservations = useQuery({
    queryKey: ['reservations', restaurantId, isoToday()],
    enabled: Boolean(restaurantId),
    queryFn: () => booking.list(restaurantId!, { date: isoToday() }),
  })

  const sessions = useQuery({
    queryKey: ['sessions', restaurantId],
    enabled: Boolean(restaurantId) && canOrder,
    queryFn: () => pos.openSessions(restaurantId!),
  })

  if (restaurant.isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />

  const booked = reservations.data?.reservations ?? []
  const covers = booked
    .filter((r) => r.status !== 'CANCELLED' && r.status !== 'NO_SHOW')
    .reduce((sum, r) => sum + r.partySize, 0)
  const open = sessions.data?.sessions ?? []
  const onTables = open.reduce((sum, session) => sum + Number(session.runningTotal?.amountMinor ?? 0n), 0)
  const currency = open[0]?.runningTotal?.currency ?? (restaurant.data!.currency || 'RSD')

  const links: [string, string, boolean][] = [
    [`/uprava/${slug}/raspored`, t('schedule.title'), canSchedule],
    [`/uprava/${slug}/sala`, t('floor.title'), canFloorPlan],
    [`/uprava/${slug}/osoblje`, t('staff.title'), canStaff],
    [`/uprava/${slug}/jelovnik`, t('menuAdmin.title'), canMenu],
    [`/uprava/${slug}/istorija`, t('timeline.title'), canTimeline],
    [`/sala/${slug}`, t('nav.staff'), canFloor],
  ]

  return (
    <div style={{ maxWidth: 900, margin: '0 auto', padding: 'var(--sp-4)', display: 'grid', gap: 'var(--sp-4)' }}>
      <h1 style={{ fontSize: 'var(--fs-xl)', margin: 0 }}>{restaurant.data!.name}</h1>

      <div style={{ display: 'grid', gap: 'var(--sp-3)', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))' }}>
        <Stat label={t('reservation.guests')} value={String(covers)} />
        <Stat label={t('nav.guest')} value={String(booked.length)} />
        <Stat label={t('pos.order')} value={String(open.length)} />
        <Stat
          label={t('pos.total')}
          value={formatMoney(create(MoneySchema, { amountMinor: BigInt(onTables), currency }))}
        />
      </div>

      <Panel title={t('nav.manage')}>
        <div style={{ display: 'flex', gap: 'var(--sp-3)', flexWrap: 'wrap' }}>
          {links
            .filter(([, , allowed]) => allowed)
            .map(([to, label]) => (
              <Link key={to} to={to}>
                {label}
              </Link>
            ))}
        </div>
      </Panel>
    </div>
  )
}

function Stat({ label, value }: { label: string; value: string }) {
  return (
    <Panel>
      <div style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}>{label}</div>
      <div style={{ fontSize: 'var(--fs-xl)', fontWeight: 700 }}>{value}</div>
    </Panel>
  )
}
