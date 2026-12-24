import { useDeferredValue, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { booking } from '@/api/booking'
import { useActionKey } from '@/api/idempotency'
import { at, uuids } from '@/api/request'
import { SlotPicker } from '@/components/SlotPicker'
import { Badge, Button, ErrorNotice, Field, NumberInput, Sheet } from '@/components/ui'
import { BIGGEST_PARTY } from './floorModel'
import { instantOf, type IsoDate } from '@/lib/dates'
import { formatDateTime, people } from '@/lib/format'
import { language } from '@/i18n'
import { useAction, useHere } from '@/routes/here'
import type { AvailabilityOffer } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'

/** A booking somebody on the staff takes down, usually over the phone. */
export function NewBookingSheet({ date: startOn, onClose }: { date: IsoDate; onClose: () => void }) {
  const { t } = useTranslation()
  const { id, timezone } = useHere()
  const once = useActionKey()
  const [date, setDate] = useState(startOn)
  const [partySize, setPartySize] = useState(2)
  const [offer, setOffer] = useState<AvailabilityOffer | null>(null)
  const [form, setForm] = useState({ contactName: '', contactPhone: '', contactEmail: '', occasion: '', guestNote: '', source: 'PHONE', language: language() })
  const field = (name: keyof typeof form) => ({
    className: 'input',
    value: form[name],
    onChange: (event: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>) =>
      setForm({ ...form, [name]: event.target.value }),
  })
  const create = useAction(
    (chosen: AvailabilityOffer) =>
      once((key) =>
        booking.create(
          id,
          {
            ...form,
            date,
            partySize,
            seatingAt: at(instantOf(chosen.seatingAt)!),
            tableUnitIds: uuids(chosen.tableUnitIds.map((unit) => unit.value)),
          },
          key,
        ),
      ),
    { stale: ['reservations', 'day-grid', 'guests', 'timeline'], onDone: onClose },
  )

  return (
    <Sheet title={t('bookings.new')} wide onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          if (offer) create.mutate(offer)
        }}
      >
        <div className="pair">
          <Field label={t('booking.date')}>
            <input
              className="input"
              type="date"
              required
              value={date}
              onChange={(e) => {
                setDate(e.target.value)
                setOffer(null)
              }}
            />
          </Field>
          <Field label={t('booking.partySize')}>
            <NumberInput
              required
              min={1}
              max={BIGGEST_PARTY}
              value={partySize}
              onChange={(value) => {
                setPartySize(value)
                setOffer(null)
              }}
            />
          </Field>
        </div>
        {offer ? (
          <p className="row">
            <strong>{formatDateTime(instantOf(offer.seatingAt), timezone)}</strong> · {people(partySize)}
            <Badge>{t('booking.table', { label: offer.label })}</Badge>
            <Button small onClick={() => setOffer(null)}>
              {t('booking.otherTime')}
            </Button>
          </p>
        ) : (
          partySize > 0 && <SlotPicker restaurantId={id} timezone={timezone} date={date} partySize={partySize} forStaff onPick={setOffer} />
        )}

        {offer && (
          <>
            <Field label={t('booking.name')}>
              <input {...field('contactName')} required maxLength={120} />
            </Field>
            <KnownGuests
              query={form.contactName || form.contactPhone}
              onPick={(guest) =>
                setForm({ ...form, contactName: guest.fullName, contactPhone: guest.phone || form.contactPhone, contactEmail: guest.email || form.contactEmail })
              }
            />
            <div className="pair">
              <Field label={t('booking.phone')}>
                <input {...field('contactPhone')} type="tel" maxLength={30} required={!form.contactEmail} />
              </Field>
              <Field label={t('booking.email')}>
                <input {...field('contactEmail')} type="email" maxLength={254} />
              </Field>
            </div>
            <div className="pair">
              <Field label={t('bookings.source')}>
                <select {...field('source')}>
                  <option value="PHONE">{t('reservation.source.PHONE')}</option>
                  <option value="STAFF">{t('reservation.source.STAFF')}</option>
                </select>
              </Field>
              <Field label={t('bookings.language')}>
                <select {...field('language')}>
                  <option value="sr">{t('app.sr')}</option>
                  <option value="en">{t('app.en')}</option>
                </select>
              </Field>
            </div>
            <Field label={t('booking.occasion')}>
              <input {...field('occasion')} maxLength={120} />
            </Field>
            <Field label={t('reservation.guestNote')}>
              <textarea {...field('guestNote')} maxLength={500} />
            </Field>
          </>
        )}
        <ErrorNotice error={create.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={!offer || create.isPending}>
            {t('booking.submit')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}

const ENOUGH_LETTERS = 3
const MOST = 5

/** People who have been here before, so their number need not be asked for again. */
function KnownGuests({ query, onPick }: { query: string; onPick: (guest: { fullName: string; phone: string; email: string }) => void }) {
  const { id } = useHere()
  const wanted = useDeferredValue(query.trim())
  const found = useQuery({
    queryKey: ['guests', id, wanted],
    enabled: wanted.length >= ENOUGH_LETTERS,
    queryFn: () => booking.guests(id, wanted),
  })
  const others = found.data?.guests.filter((guest) => guest.fullName !== query && guest.phone !== query) ?? []
  if (wanted.length < ENOUGH_LETTERS || others.length === 0) return null
  return (
    <div className="row field">
      {others.slice(0, MOST).map((guest) => (
        <Button key={guest.id?.value} small onClick={() => onPick(guest)}>
          {guest.fullName} {guest.phone && <span className="dim">{guest.phone}</span>}
        </Button>
      ))}
    </div>
  )
}
