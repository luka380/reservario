import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { booking } from '@/api/booking'
import { Button, Check, ErrorNotice, Field, Loaded, Sheet } from '@/components/ui'
import { instantOf, msOf, type IsoDate } from '@/lib/dates'
import { formatDay, formatTime, people } from '@/lib/format'
import { useNow } from '@/lib/useNow'
import { useAction, useHere } from '@/routes/here'
import { FLOOR } from './stale'
import { useBookings } from './useFloor'

/** Closing does not cancel anybody by itself, so whoever does it is shown who is still expected. */
export function CloseDaySheet({ date, close, onClose }: { date: IsoDate; close: (note: string) => Promise<unknown>; onClose: () => void }) {
  const { t } = useTranslation()
  const { timezone, can } = useHere()
  const now = useNow()
  const bookings = useBookings(date)
  const [note, setNote] = useState('')
  const [cancelThem, setCancelThem] = useState(true)
  const expected = (bookings.data?.reservations ?? []).filter(
    (reservation) => reservation.status === 'CONFIRMED' && msOf(reservation.endsAt) > now,
  )
  const mayCancel = can('reservation:cancel')

  const closing = useAction(
    async () => {
      await close(note.trim())
      if (!cancelThem || !mayCancel) return
      const reason = note.trim() || t('today.closedReason')
      for (const reservation of expected) await booking.cancel(reservation.id!.value, { reason })
    },
    { stale: ['days', 'schedule-preview', ...FLOOR], onDone: onClose },
  )

  return (
    <Sheet title={`${t('today.close')} · ${formatDay(date, 'short')}`} onClose={onClose}>
      <form
        className="stack"
        onSubmit={(event) => {
          event.preventDefault()
          closing.mutate()
        }}
      >
        <Loaded query={bookings}>
          {() =>
            expected.length === 0 ? (
              <p className="flush">{t('today.nobodyExpected')}</p>
            ) : (
              <div className="notice notice--warn">
                <strong>{t('today.expected', { count: expected.length })}</strong>
                <ul className="list list--tight">
                  {expected.map((reservation) => (
                    <li key={reservation.id?.value} className="row row--between">
                      <span>
                        {formatTime(instantOf(reservation.seatingAt), timezone)} {reservation.contactName}
                      </span>
                      <span className="dim">
                        {people(reservation.partySize)} {reservation.contactPhone && `· ${reservation.contactPhone}`}
                      </span>
                    </li>
                  ))}
                </ul>
                {mayCancel ? (
                  <Check label={t('today.cancelThem')} checked={cancelThem} onChange={setCancelThem} />
                ) : (
                  <p>{t('today.callThem')}</p>
                )}
              </div>
            )
          }
        </Loaded>
        <Field label={t('today.whyClosed')} hint={t('today.whyClosedHint')}>
          <input className="input" maxLength={200} value={note} onChange={(e) => setNote(e.target.value)} />
        </Field>
        <ErrorNotice error={closing.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="danger" disabled={closing.isPending || !bookings.data}>
            {t('today.close')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}

