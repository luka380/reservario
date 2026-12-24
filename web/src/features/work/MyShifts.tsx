import { useTranslation } from 'react-i18next'
import { useQueries, useQuery } from '@tanstack/react-query'
import { restaurants } from '@/api/restaurants'
import { staff } from '@/api/staff'
import { useSession } from '@/auth/session'
import { Empty, ErrorNotice, Loaded, Page, Panel, Spinner } from '@/components/ui'
import { addDays, instantOf, isoOf, msOf, todayIn } from '@/lib/dates'
import { formatDay, formatTime } from '@/lib/format'
import type { Restaurant } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'

const DAYS_AHEAD = 30

/** When and where the person signed in works next, at every restaurant they work for. */
export default function MyShifts() {
  const { t } = useTranslation()
  const profile = useSession((s) => s.profile)
  const mine = useQuery({ queryKey: ['my-restaurants', profile?.id?.value], queryFn: restaurants.mine })
  return (
    <Page width="narrow" title={t('nav.myShifts')} subtitle={t('shifts.subtitle')}>
      <Loaded query={mine}>{({ restaurants: places }) => <Shifts places={places.filter((place) => place.status !== 'RETIRED')} />}</Loaded>
    </Page>
  )
}

function Shifts({ places }: { places: Restaurant[] }) {
  const { t } = useTranslation()
  const { shifts, pending, error } = useQueries({
    queries: places.map((place) => {
      const today = todayIn(place.timezone)
      return {
        queryKey: ['my-shifts', place.id!.value, today],
        queryFn: () => staff.myShifts(place.id!.value, today, addDays(today, DAYS_AHEAD)),
      }
    }),
    combine: (results) => ({
      pending: results.some((result) => result.isPending),
      error: results.find((result) => result.error)?.error,
      shifts: results
        .flatMap((result, index) => (result.data?.shifts ?? []).map((shift) => ({ shift, place: places[index]! })))
        .sort((a, b) => msOf(a.shift.startsAt) - msOf(b.shift.startsAt)),
    }),
  })

  if (error) return <ErrorNotice error={error} />
  if (pending) return <Spinner />
  if (shifts.length === 0) return <Empty title={t('shifts.none')} hint={t('shifts.noneHint')} />
  return (
    <Panel>
      <ul className="list">
        {shifts.map(({ shift, place }) => (
          <li key={shift.id?.value} className="row row--between">
            <div>
              <strong>{formatDay(isoOf(shift.businessDate))}</strong>
              <div className="dim">{place.name}</div>
            </div>
            <div>
              <span className="num">
                {formatTime(instantOf(shift.startsAt), place.timezone)}–{formatTime(instantOf(shift.endsAt), place.timezone)}
              </span>{' '}
              · {t(`staff.position.${shift.position}`)}
            </div>
          </li>
        ))}
      </ul>
    </Panel>
  )
}
