import { useMemo } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { booking } from '@/api/booking'
import { schedules } from '@/api/schedules'
import { instantOf, msOf, type IsoDate } from '@/lib/dates'
import { formatTime } from '@/lib/format'
import type { BusinessDay } from '@/api/gen/reservario/restaurant/v1/schedule_service_pb.js'
import type { AvailabilityOffer } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'
import { Button, Empty, Loaded } from './ui'

/** What the server offers for a party on a day. Exported so a screen can look an offer up by its time. */
export const useOffers = (restaurantId: string, date: IsoDate, partySize: number, areaId?: string, forStaff?: boolean) =>
  useQuery({
    queryKey: ['availability', restaurantId, date, partySize, areaId, forStaff],
    enabled: date !== '',
    staleTime: 0,
    queryFn: () => booking.availability(restaurantId, { date, partySize, areaId, forStaff }),
  })

/** The free times, one button each, under the service they belong to. */
export function SlotPicker({
  restaurantId,
  timezone,
  date,
  partySize,
  areaId,
  forStaff,
  disabled,
  onPick,
}: {
  restaurantId: string
  timezone: string
  date: IsoDate
  partySize: number
  areaId?: string
  /** Staff may be offered tables that have to be joined, which guests are not. */
  forStaff?: boolean
  disabled?: boolean
  onPick: (offer: AvailabilityOffer) => void
}) {
  const { t } = useTranslation()
  const offers = useOffers(restaurantId, date, partySize, areaId, forStaff)
  const day = useQuery({
    queryKey: ['days', restaurantId, date, date],
    enabled: date !== '',
    queryFn: () => schedules.days(restaurantId, date, date),
  })
  const services = useMemo(() => byService(offers.data?.offers ?? [], day.data?.days[0]), [offers.data, day.data])

  return (
    <Loaded query={offers}>
      {(answer) => {
        const note = day.data?.days[0]?.note
        if (!answer.open) return <Empty title={t('booking.closed')} hint={note || t('booking.tryAnotherDay')} />
        if (services.length === 0) return <Empty title={t('booking.noOffers')} hint={t('booking.tryAnotherDay')} />
        return (
          <div className="stack">
            {note && <p className="notice flush">{note}</p>}
            {services.map(([name, times]) => (
              <section key={name}>
                <h3>{name || t('booking.times')}</h3>
                <div className="slots">
                  {times.map((offer) => (
                    <Button key={msOf(offer.seatingAt)} disabled={disabled} onClick={() => onPick(offer)}>
                      {formatTime(instantOf(offer.seatingAt), timezone)}
                      {offer.requiresMerge && <span className="small">{t('booking.joined')}</span>}
                    </Button>
                  ))}
                </div>
              </section>
            ))}
          </div>
        )
      }}
    </Loaded>
  )
}

/**
 * The server sends an offer for each free table. A guest chooses an hour and not a table, so
 * only the first, which it ranked best, is kept for each time.
 */
export function byService(offers: AvailabilityOffer[], day: BusinessDay | undefined): [string, AvailabilityOffer[]][] {
  const windows = [...(day?.windows ?? [])].sort((a, b) => msOf(b.opensAt) - msOf(a.opensAt))
  const best = new Map<number, AvailabilityOffer>()
  for (const offer of offers) if (!best.has(msOf(offer.seatingAt))) best.set(msOf(offer.seatingAt), offer)

  const services = new Map<string, AvailabilityOffer[]>()
  for (const [time, offer] of [...best].sort(([a], [b]) => a - b)) {
    const name = windows.find((window) => time >= msOf(window.opensAt))?.name ?? ''
    services.set(name, [...(services.get(name) ?? []), offer])
  }
  return [...services]
}
