import { useCallback, useEffect, useMemo, useState } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery } from '@tanstack/react-query'
import { booking, restaurants, schedules } from '@/api/endpoints'
import { ApiError, toApiError } from '@/api/problem'
import { useActionKey } from '@/api/idempotency'
import { useSession } from '@/auth/session'
import { formatTime, instantOf, isoToday, people } from '@/lib/format'
import { Button, ErrorNotice, Field, Panel, Spinner, inputStyle } from '@/components/ui'
import type { AvailabilityOffer } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'

type Step = 'when' | 'time' | 'details' | 'done'

const HOLD_SECONDS = 90

export default function BookingFlow() {
  const { slug = '' } = useParams()
  const { t } = useTranslation()
  const navigate = useNavigate()
  const profile = useSession((s) => s.profile)

  const [step, setStep] = useState<Step>('when')
  const [date, setDate] = useState(isoToday())
  const [partySize, setPartySize] = useState(2)
  const [chosen, setChosen] = useState<AvailabilityOffer | null>(null)
  const [hold, setHold] = useState<{ token: string; expiresAt: number } | null>(null)
  // Prefilled from the profile at first render rather than synced by an effect. Syncing
  // fights the person typing: anything they change is a value the effect may write back.
  const [details, setDetails] = useState(() => ({
    name: profile?.displayName ?? '',
    phone: profile?.phone ?? '',
    email: profile?.email ?? '',
    occasion: '',
    note: '',
  }))
  const [error, setError] = useState<unknown>(null)
  const [confirmedCode, setConfirmedCode] = useState<string | null>(null)

  // One key for the whole attempt, so the automatic retry after a token refresh — and the
  // guest pressing Confirm twice on a slow connection — both mean one reservation.
  const actionKey = useActionKey()

  const signedIn = useSession((state) => state.accessToken !== null)
  const location = useLocation()

  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  const restaurantId = restaurant.data?.id?.value
  const timezone = restaurant.data?.timezone ?? 'Europe/Belgrade'



  const availability = useQuery({
    queryKey: ['availability', restaurantId, date, partySize],
    enabled: Boolean(restaurantId) && step !== 'when',
    queryFn: () => booking.availability({ restaurantId: restaurantId!, date, partySize }),
  })

  const day = useQuery({
    queryKey: ['days', restaurantId, date],
    enabled: Boolean(restaurantId) && step !== 'when',
    queryFn: () => schedules.day(restaurantId!, date),
  })

  /**
   * Offers grouped by the service they fall in, one chip per time.
   *
   * The server returns an offer per free table, so a quiet evening produces the same time
   * three times over. A guest choosing dinner is picking an hour, not a table — the extra
   * chips only make the grid harder to read. The first offer for each time is kept, which
   * is the one the server already ranked best.
   *
   * Grouped by *Ručak* and *Večera* rather than by room, because that is how someone
   * thinks about when to eat. Both come from the day's own windows, so a restaurant with
   * one service shows one group and a restaurant with three shows three.
   */
  const grouped = useMemo(() => {
    const windows = (day.data?.windows ?? [])
      .map((window) => ({
        name: window.name,
        opensAt: instantOf(window.opensAt)?.getTime() ?? 0,
      }))
      .sort((a, b) => a.opensAt - b.opensAt)

    const groups = new Map<string, Map<number, AvailabilityOffer>>()
    for (const offer of availability.data?.offers ?? []) {
      const at = instantOf(offer.seatingAt)?.getTime() ?? 0
      const service = [...windows].reverse().find((window) => at >= window.opensAt)
      const key = service?.name ?? t('booking.pickTime')
      const bucket = groups.get(key) ?? new Map<number, AvailabilityOffer>()
      if (!bucket.has(at)) bucket.set(at, offer)
      groups.set(key, bucket)
    }

    return [...groups.entries()].map(
      ([name, byTime]) => [name, [...byTime.entries()].sort(([a], [b]) => a - b).map(([, offer]) => offer)] as const,
    )
  }, [availability.data, day.data, t])

  const holdExpired = useCallback(() => {
    setHold(null)
    setChosen(null)
    setError(null)
    setStep('time')
    void availability.refetch()
  }, [availability])

  const holdMutation = useMutation({
    mutationFn: (offer: AvailabilityOffer) =>
      booking.hold(
        restaurantId!,
        offer.tableUnitIds.map((u) => u.value),
        instantOf(offer.seatingAt)!.toISOString(),
      ),
    onSuccess: (slot, offer) => {
      setChosen(offer)
      setHold({ token: slot.holdToken, expiresAt: Date.now() + (slot.expiresInSeconds || HOLD_SECONDS) * 1000 })
      setStep('details')
    },
    onError: (failure) => setError(toApiError(failure)),
  })

  const create = useMutation({
    mutationFn: () =>
      booking.create(
        restaurantId!,
        {
          date: { year: +date.slice(0, 4), month: +date.slice(5, 7), day: +date.slice(8, 10) },
          seatingAt: instantOf(chosen!.seatingAt)!.toISOString(),
          partySize,
          tableUnitIds: chosen!.tableUnitIds.map((u) => ({ value: u.value })),
          contactName: details.name,
          contactPhone: details.phone,
          contactEmail: details.email,
          occasion: details.occasion,
          guestNote: details.note,
          source: 'WEB',
          holdToken: hold?.token ?? '',
        },
        actionKey.current(),
      ),
    onSuccess: (reservation) => {
      actionKey.done()
      setConfirmedCode(reservation.code)
      setStep('done')
    },
    onError: (failure) => setError(toApiError(failure)),
  })

  if (restaurant.isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />

  return (
    <div style={{ maxWidth: 620, margin: '0 auto', padding: 'var(--sp-5)', display: 'grid', gap: 'var(--sp-4)' }}>
      <h1 style={{ fontSize: 'var(--fs-xl)', margin: 0 }}>{restaurant.data.name}</h1>
      <Steps current={step} />

      {step === 'when' && (
        <Panel title={t('booking.pickDate')}>
          <Field label={t('booking.step.date')}>
            <input type="date" value={date} min={isoToday()} onChange={(e) => setDate(e.target.value)} style={inputStyle} />
          </Field>
          <Field label={t('booking.pickParty')}>
            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 'var(--sp-2)' }}>
              {[1, 2, 3, 4, 5, 6, 8, 10, 12].map((size) => (
                <Button
                  key={size}
                  variant={size === partySize ? 'primary' : 'ghost'}
                  onClick={() => setPartySize(size)}
                  aria-pressed={size === partySize}
                >
                  {size}
                </Button>
              ))}
            </div>
          </Field>
          <Button variant="primary" onClick={() => setStep('time')} style={{ marginTop: 'var(--sp-3)' }}>
            {t('app.next')}
          </Button>
        </Panel>
      )}

      {step === 'time' && (
        <Panel
          title={t('booking.pickTime')}
          actions={
            <span style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}>
              {people(partySize)} ·{' '}
              {availability.data?.source && t(`booking.source.${availability.data.source}`, { defaultValue: '' })}
            </span>
          }
        >
          {availability.isPending && <Spinner />}
          {availability.error != null && <ErrorNotice error={availability.error} onRetry={() => void availability.refetch()} />}
          {availability.data && !availability.data.open && <p>{t('booking.closedThatDay')}</p>}
          {availability.data?.open && availability.data.offers.length === 0 && <p>{t('booking.noOffers')}</p>}

          {grouped.map(([area, offers]) => (
            <div key={area} style={{ marginBottom: 'var(--sp-4)' }}>
              <h3 style={{ fontSize: 'var(--fs-base)', margin: '0 0 var(--sp-2)' }}>{area}</h3>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 'var(--sp-2)' }}>
                {offers.map((offer) => (
                  <Button
                    key={`${offer.label}-${instantOf(offer.seatingAt)?.toISOString()}`}
                    onClick={() => holdMutation.mutate(offer)}
                    disabled={holdMutation.isPending}
                    style={{ flexDirection: 'column' }}
                  >
                    <span>{formatTime(instantOf(offer.seatingAt), timezone)}</span>
                    {offer.requiresMerge && (
                      <span style={{ fontSize: 'var(--fs-sm)', color: 'var(--c-text-dim)' }}>
                        {t('booking.requiresMerge')}
                      </span>
                    )}
                  </Button>
                ))}
              </div>
            </div>
          ))}
          <Button onClick={() => setStep('when')}>{t('app.back')}</Button>
        </Panel>
      )}

      {step === 'details' && chosen && !signedIn && (
        // Asked here rather than at submit. Booking needs an account — the reservation is
        // tied to one so the guest can find and cancel it later — and discovering that
        // after filling in a form, with a hold ticking down, is the worst moment to learn it.
        <Panel title={t('booking.signInToConfirm')}>
          <HoldCountdown hold={hold} onExpired={holdExpired} />
          <p style={{ color: 'var(--c-text-dim)' }}>{t('booking.signInWhy')}</p>
          <p style={{ color: 'var(--c-text-dim)' }}>{t('booking.holdKept')}</p>
          <div style={{ display: 'flex', gap: 'var(--sp-2)' }}>
            <Link to="/prijava" state={{ from: `${location.pathname}${location.search}` }}>
              <Button variant="primary">{t('auth.signIn')}</Button>
            </Link>
            <Link to="/registracija" state={{ from: `${location.pathname}${location.search}` }}>
              <Button>{t('auth.signUp')}</Button>
            </Link>
          </div>
        </Panel>
      )}

      {step === 'details' && chosen && signedIn && (
        <Panel title={t('booking.yourDetails')}>
          <HoldCountdown
            hold={hold} onExpired={holdExpired} />
          <p style={{ color: 'var(--c-text-dim)' }}>
            {formatTime(instantOf(chosen.seatingAt), timezone)} · {people(partySize)} · {chosen.label}
          </p>
          <form
            onSubmit={(e) => {
              e.preventDefault()
              setError(null)
              create.mutate()
            }}
          >
            <Field label={t('auth.displayName')}>
              <input required value={details.name} onChange={(e) => setDetails({ ...details, name: e.target.value })} style={inputStyle} />
            </Field>
            <Field label={t('auth.phone')}>
              <input required type="tel" value={details.phone} onChange={(e) => setDetails({ ...details, phone: e.target.value })} style={inputStyle} />
            </Field>
            <Field label={t('auth.email')}>
              <input type="email" value={details.email} onChange={(e) => setDetails({ ...details, email: e.target.value })} style={inputStyle} />
            </Field>
            <Field label={t('booking.occasion')}>
              <input value={details.occasion} onChange={(e) => setDetails({ ...details, occasion: e.target.value })} style={inputStyle} />
            </Field>
            <Field label={t('booking.note')}>
              <textarea value={details.note} onChange={(e) => setDetails({ ...details, note: e.target.value })} style={{ ...inputStyle, minHeight: 80, paddingTop: 'var(--sp-2)' }} />
            </Field>

            <BookingFailure error={error} timezone={timezone} onPickAnother={() => setStep('time')} />

            <Button type="submit" variant="primary" disabled={create.isPending} style={{ width: '100%' }}>
              {create.isPending ? t('booking.submitting') : t('booking.submit')}
            </Button>
          </form>
        </Panel>
      )}

      {step === 'done' && confirmedCode && (
        <Panel title={t('booking.confirmed')}>
          <p style={{ fontSize: 'var(--fs-lg)' }}>
            {t('booking.code')}: <strong>{confirmedCode}</strong>
          </p>
          <Button variant="primary" onClick={() => void navigate(`/rezervacija/${confirmedCode}`)}>
            {t('app.next')}
          </Button>
        </Panel>
      )}
    </div>
  )
}

/**
 * A booking failure that the guest can act on.
 *
 * `SLOT_TAKEN` carries the alternatives the server already worked out, so the honest thing
 * is to offer them here rather than send someone back to an empty screen to guess again.
 */
function BookingFailure({
  error,
  timezone,
  onPickAnother,
}: {
  error: unknown
  timezone: string
  onPickAnother: () => void
}) {
  const { t } = useTranslation()
  if (error == null) return null
  const api = error instanceof ApiError ? error : null

  if (api?.code === 'SLOT_TAKEN') {
    return (
      <div role="alert" style={{ marginBottom: 'var(--sp-3)' }}>
        <strong>{t('booking.slotTaken')}</strong>
        {api.alternatives.length > 0 && (
          <>
            <p style={{ margin: 'var(--sp-2) 0' }}>{t('booking.alternatives')}</p>
            <div style={{ display: 'flex', gap: 'var(--sp-2)', flexWrap: 'wrap' }}>
              {api.alternatives.map((alternative) => (
                <Button key={alternative} onClick={onPickAnother}>
                  {alternative.includes('T') ? formatTime(alternative, timezone) : alternative}
                </Button>
              ))}
            </div>
          </>
        )}
      </div>
    )
  }

  if (api?.code === 'PARTY_TOO_LARGE') {
    return (
      <p role="alert" style={{ color: 'var(--c-danger)' }}>
        {t('booking.partyTooLarge', { max: api.problem.max })}
      </p>
    )
  }

  if (api?.code === 'BEYOND_BOOKING_HORIZON') {
    return (
      <p role="alert" style={{ color: 'var(--c-danger)' }}>
        {t('booking.beyondHorizon', { days: api.problem.horizonDays })}
      </p>
    )
  }

  return <ErrorNotice error={error} />
}

/** The visible reason the guest should not wander off mid-form. */
function HoldCountdown({ hold, onExpired }: { hold: { expiresAt: number } | null; onExpired: () => void }) {
  const { t } = useTranslation()
  const [remaining, setRemaining] = useState(0)

  useEffect(() => {
    if (!hold) return
    const tick = () => {
      const left = Math.max(0, Math.ceil((hold.expiresAt - Date.now()) / 1000))
      setRemaining(left)
      if (left === 0) onExpired()
    }
    tick()
    const timer = setInterval(tick, 1000)
    return () => clearInterval(timer)
  }, [hold, onExpired])

  if (!hold) return null
  return (
    <p aria-live="polite" style={{ color: remaining < 20 ? 'var(--c-danger)' : 'var(--c-text-dim)' }}>
      {t('booking.holdCountdown', { seconds: remaining })}
    </p>
  )
}

function Steps({ current }: { current: Step }) {
  const { t } = useTranslation()
  const steps: [Step, string][] = [
    ['when', t('booking.step.date')],
    ['time', t('booking.step.time')],
    ['details', t('booking.step.details')],
    ['done', t('booking.step.done')],
  ]
  return (
    <ol style={{ display: 'flex', gap: 'var(--sp-3)', listStyle: 'none', padding: 0, margin: 0, color: 'var(--c-text-dim)' }}>
      {steps.map(([step, label]) => (
        <li key={step} aria-current={step === current ? 'step' : undefined} style={{ fontWeight: step === current ? 700 : 400, color: step === current ? 'var(--c-text)' : undefined }}>
          {label}
        </li>
      ))}
    </ol>
  )
}
