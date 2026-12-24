import { useEffect, useState } from 'react'
import { Link, useLocation, useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { booking } from '@/api/booking'
import { useActionKey } from '@/api/idempotency'
import { ApiError } from '@/api/problem'
import { at, uuids } from '@/api/request'
import { floorPlans, restaurants } from '@/api/restaurants'
import { useSession } from '@/auth/session'
import { language } from '@/i18n'
import { SlotPicker, useOffers } from '@/components/SlotPicker'
import { Badge, Button, ButtonLink, Empty, ErrorNotice, Field, Loaded, Page, Panel } from '@/components/ui'
import { addDays, instantOf, msOf, todayIn } from '@/lib/dates'
import { formatDateTime, formatTime, people, zoneDiffers } from '@/lib/format'
import { useNow } from '@/lib/useNow'
import type { Restaurant } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import type { AvailabilityOffer } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'
import { keepHold, keepProof, keptHold, type PendingHold } from './pending'

export default function BookingFlow() {
  const { slug = '' } = useParams()
  const { t } = useTranslation()
  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  return (
    <Page width="narrow">
      <Loaded query={restaurant}>
        {(place) =>
          place.status === 'ACTIVE' ? (
            <Flow place={place} />
          ) : (
            <Empty title={t('booking.notOpenYet')}>
              <ButtonLink to={`/r/${place.slug}`}>{t('app.back')}</ButtonLink>
            </Empty>
          )
        }
      </Loaded>
    </Page>
  )
}

function Flow({ place }: { place: Restaurant }) {
  const { t } = useTranslation()
  const id = place.id!.value
  const [hold, setHold] = useState<PendingHold | null>(() => keptHold(id))
  const [lost, setLost] = useState<'expired' | ApiError | null>(null)
  // Kept here, so that a table that is lost does not take what was typed with it.
  const [typed, setTyped] = useState<Partial<GuestDetails>>({})

  const change = (next: PendingHold | null) => {
    keepHold(next)
    setHold(next)
  }

  return (
    <>
      <header>
        <h1 className="flush">{place.name}</h1>
        <ol className="steps">
          <li aria-current={hold ? undefined : 'step'}>{t('booking.step.time')}</li>
          <li aria-current={hold ? 'step' : undefined}>{t('booking.step.details')}</li>
        </ol>
      </header>
      {hold ? (
        <Details
          place={place}
          hold={hold}
          typed={typed}
          onType={setTyped}
          onBack={() => {
            // It lapses by itself in two minutes, so there is nothing to say if this fails.
            void booking.releaseHold(id, hold).catch(() => undefined)
            change(null)
          }}
          onLost={(why) => {
            setLost(why)
            change(null)
          }}
        />
      ) : (
        <ChooseTime
          place={place}
          lost={lost}
          onHeld={(next) => {
            setLost(null)
            change(next)
          }}
        />
      )}
    </>
  )
}

function ChooseTime({ place, lost, onHeld }: { place: Restaurant; lost: 'expired' | ApiError | null; onHeld: (hold: PendingHold) => void }) {
  const { t } = useTranslation()
  const id = place.id!.value
  const today = todayIn(place.timezone)
  const [search, setSearch] = useSearchParams()
  const date = search.get('datum') ?? today
  const partySize = Math.min(Math.max(Number(search.get('gostiju')) || 2, place.minPartySize), place.maxPartySize)
  const areaId = search.get('prostor') ?? ''
  const set = (key: string, value: string) =>
    setSearch(
      (before) => {
        const next = new URLSearchParams(before)
        if (value) next.set(key, value)
        else next.delete(key)
        return next
      },
      { replace: true },
    )

  const plan = useQuery({ queryKey: ['floor-plan', id], queryFn: () => floorPlans.get(id) })
  const areas = plan.data?.areas.filter((area) => area.status === 'ACTIVE') ?? []
  const offers = useOffers(id, date, partySize, areaId || undefined)

  const take = useMutation({
    mutationFn: (offer: AvailabilityOffer) =>
      booking.hold(id, offer.tableUnitIds.map((unit) => unit.value), instantOf(offer.seatingAt)!),
    onSuccess: (hold, offer) => onHeld({ ...hold, restaurantId: id, date, partySize, tableLabel: offer.label }),
    // Somebody was quicker, and the times on the screen are no longer true.
    onError: () => void offers.refetch(),
  })
  const problem = take.error ?? lost

  return (
    <>
      <Panel>
        <div className="pair">
          <Field label={t('booking.date')}>
            <input
              className="input"
              type="date"
              value={date}
              min={today}
              max={addDays(today, place.bookingHorizonDays)}
              onChange={(e) => set('datum', e.target.value)}
            />
          </Field>
          <Field label={t('booking.partySize')}>
            <select className="input" value={partySize} onChange={(e) => set('gostiju', e.target.value)}>
              {Array.from({ length: place.maxPartySize - place.minPartySize + 1 }, (_, i) => place.minPartySize + i).map((size) => (
                <option key={size} value={size}>
                  {people(size)}
                </option>
              ))}
            </select>
          </Field>
          {areas.length > 1 && (
            <Field label={t('booking.area')}>
              <select className="input" value={areaId} onChange={(e) => set('prostor', e.target.value)}>
                <option value="">{t('booking.anyArea')}</option>
                {areas.map((area) => (
                  <option key={area.id?.value} value={area.id?.value}>
                    {area.name}
                  </option>
                ))}
              </select>
            </Field>
          )}
        </div>
        {place.phone && <p className="small dim flush">{t('booking.biggerParty', { phone: place.phone })}</p>}
      </Panel>

      {problem === 'expired' && (
        <div role="alert" className="notice notice--warn">
          {t('booking.holdExpired')}
        </div>
      )}
      {problem !== null && problem !== 'expired' && (
        <Taken
          error={problem}
          timezone={place.timezone}
          offers={offers.data?.offers ?? []}
          onPick={(offer) => take.mutate(offer)}
        />
      )}

      <Panel title={t('booking.pickTime')}>
        {zoneDiffers(place.timezone) && <p className="small dim">{t('booking.localTime')}</p>}
        <SlotPicker
          restaurantId={id}
          timezone={place.timezone}
          date={date}
          partySize={partySize}
          areaId={areaId || undefined}
          disabled={take.isPending}
          onPick={(offer) => take.mutate(offer)}
        />
      </Panel>
    </>
  )
}

/** The time went to somebody else. The server names others, and each is one press away. */
function Taken({
  error,
  timezone,
  offers,
  onPick,
}: {
  error: unknown
  timezone: string
  offers: AvailabilityOffer[]
  onPick: (offer: AvailabilityOffer) => void
}) {
  const { t } = useTranslation()
  if (!(error instanceof ApiError) || error.code !== 'SLOT_TAKEN') return <ErrorNotice error={error} />
  const others = error.alternatives.flatMap((time) => offers.find((offer) => msOf(offer.seatingAt) === Date.parse(time)) ?? [])
  return (
    <div role="alert" className="notice notice--warn">
      <strong>{t('booking.slotTaken')}</strong>
      {others.length > 0 && (
        <>
          <p>{t('booking.alternatives')}</p>
          <div className="slots">
            {others.map((offer) => (
              <Button key={msOf(offer.seatingAt)} onClick={() => onPick(offer)}>
                {formatTime(instantOf(offer.seatingAt), timezone)}
              </Button>
            ))}
          </div>
        </>
      )}
    </div>
  )
}

interface GuestDetails {
  contactName: string
  contactPhone: string
  contactEmail: string
  occasion: string
  guestNote: string
}

function Details({
  place,
  hold,
  typed,
  onType,
  onBack,
  onLost,
}: {
  place: Restaurant
  hold: PendingHold
  typed: Partial<GuestDetails>
  onType: (typed: Partial<GuestDetails>) => void
  onBack: () => void
  onLost: (why: 'expired' | ApiError) => void
}) {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const location = useLocation()
  const queryClient = useQueryClient()
  const profile = useSession((s) => s.profile)
  const once = useActionKey()
  const form: GuestDetails = {
    contactName: profile?.displayName ?? '',
    contactPhone: profile?.phone ?? '',
    contactEmail: profile?.email ?? '',
    occasion: '',
    guestNote: '',
    ...typed,
  }
  const field = (name: keyof typeof form) => ({
    className: 'input',
    value: form[name],
    onChange: (event: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) =>
      onType({ ...typed, [name]: event.target.value }),
  })

  const confirm = useMutation({
    mutationFn: () => {
      const wanted = {
        ...form,
        date: hold.date,
        seatingAt: at(hold.seatingAt),
        partySize: hold.partySize,
        tableUnitIds: uuids(hold.unitIds),
        source: 'WEB',
        holdToken: hold.token,
        language: language(),
      }
      return once((key) => booking.create(place.id!.value, wanted, key))
    },
    onSuccess: (reservation) => {
      keepHold(null)
      keepProof(reservation.code, form.contactEmail || form.contactPhone)
      void queryClient.invalidateQueries({ queryKey: ['my-reservations'] })
      void navigate(`/rezervacija/${reservation.code}`, { replace: true, state: { justBooked: true } })
    },
    onError: (failure) => {
      if (failure instanceof ApiError && failure.code === 'SLOT_TAKEN') onLost(failure)
    },
  })

  return (
    <Panel title={t('booking.yourDetails')}>
      <p>
        <strong>{formatDateTime(hold.seatingAt, place.timezone)}</strong> · {people(hold.partySize)} ·{' '}
        <Badge>{t('booking.table', { label: hold.tableLabel })}</Badge>
      </p>
      <Countdown until={hold.expiresAt} onOver={() => onLost('expired')} />
      {!profile && (
        <p className="small dim">
          {t('booking.signInOptional')}{' '}
          <Link to="/prijava" state={{ from: location.pathname + location.search }}>
            {t('auth.signIn')}
          </Link>
        </p>
      )}
      <form
        onSubmit={(event) => {
          event.preventDefault()
          confirm.mutate()
        }}
      >
        <Field label={t('booking.name')}>
          <input {...field('contactName')} required maxLength={120} autoComplete="name" />
        </Field>
        <div className="pair">
          <Field label={t('booking.phone')}>
            <input {...field('contactPhone')} required type="tel" maxLength={30} autoComplete="tel" />
          </Field>
          <Field label={t('booking.email')} hint={t('booking.emailHint')}>
            <input {...field('contactEmail')} type="email" maxLength={254} autoComplete="email" />
          </Field>
        </div>
        <Field label={t('booking.occasion')}>
          <input {...field('occasion')} maxLength={120} />
        </Field>
        <Field label={t('booking.note')} hint={t('booking.noteHint')}>
          <textarea {...field('guestNote')} maxLength={500} />
        </Field>
        <ErrorNotice error={confirm.error} />
        <div className="row row--end">
          <Button onClick={onBack}>{t('booking.otherTime')}</Button>
          <Button type="submit" variant="primary" disabled={confirm.isPending}>
            {t(confirm.isPending ? 'app.sending' : 'booking.submit')}
          </Button>
        </div>
      </form>
    </Panel>
  )
}

function Countdown({ until, onOver }: { until: number; onOver: () => void }) {
  const { t } = useTranslation()
  const now = useNow(1000)
  const left = Math.max(0, Math.ceil((until - now) / 1000))
  useEffect(() => {
    if (left === 0) onOver()
  })
  return (
    <p role="timer" className={left < 20 ? 'danger' : 'dim'}>
      {t('booking.heldFor', { time: `${Math.floor(left / 60)}:${String(left % 60).padStart(2, '0')}` })}
    </p>
  )
}
